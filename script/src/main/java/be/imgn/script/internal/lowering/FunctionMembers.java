package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionMember;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.LambdaForm;
import be.imgn.script.internal.semantics.LambdaForms;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.LoopTarget;
import be.imgn.script.internal.semantics.Operands;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Lowers the members of arrays and lists that take a function, and the sorts (milestone 6 design 4.2).
///
/// - **Searches** (`indexWhere`, `find`, `any`): an operation on the collection and the function, whose frame
///   protects the collection when the function may run script code (R3: a loan if it is pinned), then a
///   [BoundStatement.CollectionLoop] over its storage that passes each element, borrowed, to the function and
///   stops at the first match. `find`'s element is retained into the owners of its result.
/// - **`removeWhere`, `sortBy`, `sortByDescending`**: the indices of the place, then the function, then the whole
///   path resolved, the list checked not pinned, each storage on the path pinned, root first, in a frame of its
///   own; pass 1, a collection loop that passes each element to the function, its counted scalars retained for the
///   call, and writes the index's mark or key; the pins undone at that frame's end; then pass 2 in the runtime,
///   which runs no script code: `removeMarked()` or `sortByKeys(descending)`.
/// - **`sort`, `sortDescending`**: the place resolved, then `sortElements(descending)`, which checks it first.
///
/// The function is called through its value at each element, unless it is a lambda written there: that one is
/// **inlined** into the loop. Its captures are operands of the member's operation at its position (protected as R3
/// says, an alias's element copied into owned locals), bound to its capture locals; its parameter is bound to the
/// element's scalars; and its body, lowered as other code (no loop in it is live under M5 3.1 rule 4), is the
/// loop's body. A `return` in it stores its value into the body's result local, releases what the body holds and
/// unwinds the pins the body made (the cleanup of a `break` of a one-shot loop wrapped around the body), then
/// leaves the body.
final class FunctionMembers {

    private static final String STORAGE_NAME = "searched";

    private static final String INDEX_NAME = "index";

    private static final String FOUND_NAME = "found";

    private static final String RESULT_NAME = "result";

    private static final String ELEMENT_NAME = "element";

    private static final String REMOVED_NAME = "removed";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;
    private final Layouts layouts;

    /// The inlined bodies being lowered that hold a `return`, innermost first.
    private final Deque<InlinedBody> inlinedBodies = new ArrayDeque<>();

    FunctionMembers(
            Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames, CollectionLowering collections) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.collections = collections;
        this.layouts = expansion.layouts();
    }

    /// Returns `call`, a search, taken apart: `any`'s `bool`, or the `Option` of `indexWhere` or `find`.
    Expansion search(BoundExpression.CollectionCall call) {
        var span = call.span();
        var function = call.arguments().getFirst();
        var lambda = inlinedLambda(function);
        var owners = ownersOf(call.type(), span);
        var frame = frames.openOperation(List.of(call.receiver(), function), runsScriptCode(lambda), span);
        var statements = new ArrayList<BoundStatement>();
        var storage = searchedStorage(call.receiver(), statements);
        var callee = storage == null ? null : callee(function, lambda, statements);
        if (storage == null || callee == null) {
            return frames.closeExpansion(frame, Expansion.never(statements));
        }
        var results = resultsOf(call, statements, span);
        var counter = new LocalVariable(INDEX_NAME, BuiltinType.I32, LocalKind.HIDDEN, span);
        var target = new LoopTarget();
        var body = new ArrayList<BoundStatement>();
        var type = (CollectionType) call.receiver().type();
        var test = apply(callee, elementScalars(storage, counter, type, false, body, span), body, span);
        if (test != null) {
            var match = matchOf(call, results, owners, storage, counter, span);
            match.add(new BoundStatement.Break(target, span));
            var arm = new BoundIfArm(test, new BoundBlock(match, null, false, span));
            body.add(new BoundStatement.If(List.of(arm), null, true, span));
        }
        var loopBody = new BoundBlock(body, null, test != null, span);
        statements.add(new BoundStatement.CollectionLoop(target, storage, counter, loopBody, span));
        return frames.closeExpansion(
                frame, new Expansion(statements, CollectionLowering.readsOf(results, owners, span), true));
    }

    /// Returns `change`, `removeWhere` or a sort, lowered: an `i32` value or a value of type `()`.
    BoundExpression change(BoundExpression.CollectionChange change) {
        return switch (change.member()) {
            case SORT, SORT_DESCENDING -> sort(change);
            case REMOVE_WHERE, SORT_BY, SORT_BY_DESCENDING -> twoPasses(change);
            default -> throw new IllegalStateException("not a member that takes a function: " + change.member());
        };
    }

    /// Returns the statements of `statement` if it is a `return` of the innermost inlined body being lowered: its
    /// value stored into the body's result local, then the cleanup of what the body leaves, then the end of the
    /// body; `null` for any other statement, or outside an inlined body.
    @Nullable
    List<BoundStatement> lowerReturn(BoundStatement statement) {
        var body = inlinedBodies.peek();
        if (body == null || !(statement instanceof BoundStatement.Return returned)) {
            return null;
        }
        var span = returned.span();
        var value = returned.value();
        if (value == null) {
            throw new IllegalStateException("a return without a value in an inlined lambda: " + span);
        }
        var lowered = lowerer.lowerExpression(value);
        if (!completes(lowered)) {
            return List.of(asStatement(lowered, span));
        }
        return List.of(
                new BoundStatement.Assignment(body.result(), lowered, span),
                new BoundStatement.ExitCleanup(body.target(), span),
                new BoundStatement.Break(body.target(), span));
    }

    /// Returns `place.sort()` or `place.sortDescending()`: the place resolved, then its elements sorted by the
    /// runtime, which first traps if the collection is pinned or lent.
    private BoundExpression sort(BoundExpression.CollectionChange change) {
        var span = change.span();
        var place = change.place();
        var places = collections.places();
        var statements = new ArrayList<BoundStatement>();
        var indices = places.indices(place, statements);
        if (indices == null) {
            return unitBlock(statements, false, span);
        }
        var path = places.resolvePath(place, indices, statements, span);
        var descending = new BoundExpression.BooleanLiteral(change.member().descending(), span);
        statements.add(RuntimeCalls.statement(RuntimeCalls.call(
                CompilerRuntime.COLUMN_STORAGE_SORT_ELEMENTS, BuiltinType.UNIT, span, path.getLast(), descending)));
        places.addChanged(place, path, statements);
        return unitBlock(statements, true, span);
    }

    /// Returns `place.removeWhere(f)`, `place.sortBy(f)` or `place.sortByDescending(f)` (design 4.2, steps 1 to
    /// 6): the indices of the place, then `f`, as operands of one operation; the whole path resolved and the
    /// list checked not pinned; pass 1, its pins undone after; then pass 2.
    private BoundExpression twoPasses(BoundExpression.CollectionChange change) {
        var span = change.span();
        var place = change.place();
        var function = change.arguments().getFirst();
        var lambda = inlinedLambda(function);
        var operands = Operands.placeOperands(place, List.of(function));
        var frame = frames.openOperation(operands, runsScriptCode(lambda), span);
        var places = collections.places();
        var statements = new ArrayList<BoundStatement>();
        var indices = places.indices(place, statements);
        var callee = indices == null ? null : callee(function, lambda, statements);
        if (indices == null || callee == null) {
            return frames.close(frame, neverBlock(statements, change.type(), span));
        }
        var path = places.resolvePath(place, indices, statements, span);
        var list = ((BoundExpression.LocalRead) path.getLast()).variable();
        statements.add(RuntimeCalls.statement(RuntimeCalls.call(
                CompilerRuntime.COLUMN_STORAGE_CHECK_UNPINNED, BuiltinType.UNIT, span, path.getLast())));
        statements.addAll(firstPass(change, callee, path, span));
        var storage = RuntimeCalls.read(list, span);
        BoundExpression result = null;
        if (change.member() == CollectionMember.REMOVE_WHERE) {
            var removed =
                    RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_REMOVE_MARKED, BuiltinType.I32, span, storage);
            result = CollectionLowering.hidden(REMOVED_NAME, BuiltinType.I32, statements, removed, span);
        } else {
            var descending = new BoundExpression.BooleanLiteral(change.member().descending(), span);
            statements.add(RuntimeCalls.statement(RuntimeCalls.call(
                    CompilerRuntime.COLUMN_STORAGE_SORT_BY_KEYS, BuiltinType.UNIT, span, storage, descending)));
        }
        places.addChanged(place, path, statements);
        var block = new BoundBlock(statements, result, true, span);
        return frames.close(frame, new BoundExpression.BlockValue(block, change.type()));
    }

    /// Returns pass 1 of `change` (design 4.2, steps 3 to 5): each storage on `path` pinned, root first, in a
    /// frame whose end undoes the pins; in it, the loop over the list, the last storage of `path`, that passes each
    /// element to `callee`, its counted scalars retained into owned locals that the iteration's end releases, and
    /// writes the index's mark or key.
    private List<BoundStatement> firstPass(
            BoundExpression.CollectionChange change, Callee callee, List<BoundExpression> path, SourceSpan span) {
        var pins = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        for (var storage : path) {
            statements.add(frames.pin(storage));
        }
        var list = ((BoundExpression.LocalRead) path.getLast()).variable();
        var counter = new LocalVariable(INDEX_NAME, BuiltinType.I32, LocalKind.HIDDEN, span);
        var iteration = frames.open(span);
        var body = new ArrayList<BoundStatement>();
        var type = (CollectionType) change.place().type();
        var result = apply(callee, elementScalars(list, counter, type, true, body, span), body, span);
        if (result != null) {
            var value = Purity.isPure(result)
                    ? result
                    : CollectionLowering.hidden(RESULT_NAME, result.type(), body, result, span);
            var write = writerOf(change.member(), result.type());
            body.add(RuntimeCalls.statement(RuntimeCalls.call(
                    write,
                    BuiltinType.UNIT,
                    span,
                    RuntimeCalls.read(list, span),
                    RuntimeCalls.read(counter, span),
                    value)));
        }
        var iterationStatements = frames.closeStatements(iteration, body);
        var loopBody = new BoundBlock(iterationStatements, null, result != null, span);
        statements.add(new BoundStatement.CollectionLoop(new LoopTarget(), list, counter, loopBody, span));
        return frames.closeStatements(pins, statements);
    }

    /// Returns the runtime member pass 1 of `member` calls for each index: the mark of `removeWhere`, or the key
    /// of `sortBy`, of type `keyType`.
    private static RuntimeMember writerOf(CollectionMember member, Type keyType) {
        if (member == CollectionMember.REMOVE_WHERE) {
            return CompilerRuntime.COLUMN_STORAGE_MARK_FOR_REMOVAL;
        }
        if (keyType == BuiltinType.I32) {
            return CompilerRuntime.COLUMN_STORAGE_SET_INT_KEY;
        }
        if (keyType == BuiltinType.I64) {
            return CompilerRuntime.COLUMN_STORAGE_SET_LONG_KEY;
        }
        return keyType == BuiltinType.F32
                ? CompilerRuntime.COLUMN_STORAGE_SET_FLOAT_KEY
                : CompilerRuntime.COLUMN_STORAGE_SET_REFERENCE_KEY;
    }

    /// Returns the lambda `function` writes if it is a lambda literal to inline, or `null`.
    private static @Nullable LambdaSymbol inlinedLambda(BoundExpression function) {
        var lambda = LambdaForms.literalOf(function);
        return lambda != null && lambda.form() == LambdaForm.INLINED ? lambda : null;
    }

    /// Returns whether the operation that calls the function `inlined` inlines, or a function value when `inlined`
    /// is `null`, may run script code: a function value may; an inlined body when it may have an effect.
    private static boolean runsScriptCode(@Nullable LambdaSymbol inlined) {
        return inlined == null || Protections.bodyHasEffect(inlined.body());
    }

    /// Returns the owners of the counted scalars of `type`, the result of a search, made in the enclosing frame,
    /// which a store of the result moves out of: `find`'s element is retained into them.
    private List<@Nullable LocalVariable> ownersOf(Type type, SourceSpan span) {
        var owners = new ArrayList<@Nullable LocalVariable>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            owners.add(scalar.type() instanceof CountedType ? frames.ownedTemp(scalar.type(), span) : null);
        }
        return owners;
    }

    /// Lowers `receiver`, the collection a search runs over, into `statements` (protected or checked as the
    /// operation decided), and returns the hidden local the loop iterates; `null` when it cannot complete normally.
    private @Nullable LocalVariable searchedStorage(BoundExpression receiver, List<BoundStatement> statements) {
        var storage = collections.storageOperand(receiver, statements);
        if (storage == null) {
            return null;
        }
        if (storage instanceof BoundExpression.LocalRead read && read.variable().kind() == LocalKind.HIDDEN) {
            return read.variable();
        }
        var held = new LocalVariable(STORAGE_NAME, receiver.type(), LocalKind.HIDDEN, receiver.span());
        statements.add(new BoundStatement.VariableDeclaration(held, storage, receiver.span()));
        return held;
    }

    /// Lowers `function` into `statements` and returns what each element is passed to: `inlined`, its captures
    /// bound, or the function value, held by a hidden local; `null` when its evaluation cannot complete normally.
    private @Nullable Callee callee(
            BoundExpression function, @Nullable LambdaSymbol inlined, List<BoundStatement> statements) {
        if (inlined != null) {
            return bindCaptures(function, inlined, statements) ? new Callee(inlined, null) : null;
        }
        var value = collections.storageOperand(function, statements);
        if (value == null) {
            return null;
        }
        var held = value instanceof BoundExpression.LocalRead read
                ? read.variable()
                : new LocalVariable(RESULT_NAME, function.type(), LocalKind.HIDDEN, function.span());
        if (!(value instanceof BoundExpression.LocalRead)) {
            statements.add(new BoundStatement.VariableDeclaration(held, value, function.span()));
        }
        return new Callee(null, held);
    }

    /// Binds the captures of `inlined`, written as `function`, in `statements`: each read where the lambda stands,
    /// as an operand of the member's operation, borrowed (protected or checked as that operation decided), except
    /// an alias's element, copied into owned locals of the operation's frame, since the inlined body may change
    /// the collection it is an element of. Returns `false` when a capture cannot complete normally.
    private boolean bindCaptures(BoundExpression function, LambdaSymbol inlined, List<BoundStatement> statements) {
        if (!(function instanceof BoundExpression.Lambda written)) {
            return true;
        }
        var captures = inlined.captures();
        for (var index = 0; index < captures.size(); index++) {
            var source = written.captures().get(index);
            var scalars = Aliases.isAliasRead(source)
                    ? collections.evaluatedScalars(source, statements)
                    : collections.borrowedScalars(source, statements);
            if (scalars == null) {
                return false;
            }
            bind(captures.get(index).variable(), scalars, statements);
        }
        return true;
    }

    /// Adds to `statements` the declarations of the scalar locals of `variable` with `scalars`.
    private void bind(LocalVariable variable, List<BoundExpression> scalars, List<BoundStatement> statements) {
        var targets = Layouts.isCompound(variable.type()) ? expansion.scalarsOf(variable) : List.of(variable);
        for (var index = 0; index < targets.size(); index++) {
            var scalar = scalars.get(index);
            statements.add(new BoundStatement.VariableDeclaration(targets.get(index), scalar, scalar.span()));
        }
    }

    /// Returns the reads of the scalars of the element at `counter` of `storage`, a collection of type `type`: a
    /// counted one retained into an owned local of the innermost frame when `retain`, borrowed otherwise.
    private List<BoundExpression> elementScalars(
            LocalVariable storage,
            LocalVariable counter,
            CollectionType type,
            boolean retain,
            List<BoundStatement> statements,
            SourceSpan span) {
        var columns = collections.elementColumns(type);
        var scalars = layouts.layoutOf(type.elementType()).scalars();
        var reads = new ArrayList<BoundExpression>();
        for (var position = 0; position < scalars.size(); position++) {
            var scalarType = scalars.get(position).type();
            var read = CollectionLowering.columnRead(
                    RuntimeCalls.read(storage, span),
                    columns,
                    position,
                    RuntimeCalls.read(counter, span),
                    false,
                    scalarType,
                    span);
            if (retain && scalarType instanceof CountedType) {
                var owned = frames.ownedTemp(scalarType, span);
                statements.add(new BoundStatement.Assignment(owned, RuntimeCalls.retain(read), span));
                reads.add(RuntimeCalls.read(owned, span));
            } else {
                reads.add(read);
            }
        }
        return reads;
    }

    /// Adds to `statements` the call of `callee` with the element whose scalars `element` reads, and returns the
    /// expression of its result; `null` when the call cannot complete normally.
    private @Nullable BoundExpression apply(
            Callee callee, List<BoundExpression> element, List<BoundStatement> statements, SourceSpan span) {
        var inlined = callee.inlined();
        if (inlined != null) {
            bind(inlined.parameters().getFirst(), element, statements);
            return inline(inlined, statements, span);
        }
        var function = callee.function();
        if (function == null) {
            throw new IllegalStateException("a callee that is neither inlined nor a value");
        }
        var type = (FunctionType) function.type();
        var parameter = new LocalVariable(ELEMENT_NAME, type.parameterTypes().getFirst(), LocalKind.HIDDEN, span);
        bind(parameter, element, statements);
        var call = new BoundExpression.ValueCall(
                RuntimeCalls.read(function, span), List.of(RuntimeCalls.read(parameter, span)), span);
        var lowered = lowerer.lowerExpression(call);
        if (!completes(lowered)) {
            statements.add(asStatement(lowered, span));
            return null;
        }
        return lowered;
    }

    /// Adds to `statements` the body of `lambda`, inlined, and returns the expression of its result; `null` when it
    /// cannot complete normally. The body is other code: no loop in it is live (M5 3.1 rule 4). A body that holds a
    /// `return` is wrapped in a one-shot loop, which each `return` leaves after storing its value into a result
    /// local, as a `break` does: the cleanup releases the counted locals the body declared and the owned values it
    /// assigned, and unwinds the pins it made.
    private @Nullable BoundExpression inline(LambdaSymbol lambda, List<BoundStatement> statements, SourceSpan span) {
        var body = lambda.body();
        var returns = holdsReturn(body);
        var result = new LocalVariable(RESULT_NAME, lambda.type().resultType(), LocalKind.HIDDEN, span);
        var target = new LoopTarget();
        var lowered = lowerInlined(body, returns ? new InlinedBody(target, result) : null);
        var inner = new ArrayList<>(lowered.statements());
        var value = lowered.value();
        var completes = lowered.completesNormally();
        if (!returns) {
            statements.addAll(inner);
            if (completes && value == null) {
                throw new IllegalStateException("an inlined body without a value: " + span);
            }
            return completes ? value : null;
        }
        statements.add(
                new BoundStatement.VariableDeclaration(result, ResultLocals.neutralValueOf(result.type(), span), span));
        if (completes && value != null) {
            inner.add(new BoundStatement.Assignment(result, value, span));
        }
        if (completes) {
            inner.add(new BoundStatement.Break(target, span));
        }
        var once = new BoundBlock(inner, null, false, span);
        statements.add(new BoundStatement.Loop(target, null, once, List.of(), null, true, span));
        return RuntimeCalls.read(result, span);
    }

    /// Lowers `body`, an inlined lambda's, as other code: the pins of the enclosing `for var` loops hidden, so that
    /// no loop in it is live; its return statements lowered for `returns`, unless `null`.
    private BoundBlock lowerInlined(BoundBlock body, @Nullable InlinedBody returns) {
        var loops = collections.loops();
        var pinned = loops.suspendPins();
        collections.enterBody(collections.counting() || collections.handlesCollections(body));
        if (returns != null) {
            inlinedBodies.push(returns);
        }
        try {
            return lowerer.lowerBlock(body);
        } finally {
            if (returns != null) {
                inlinedBodies.pop();
            }
            collections.exitBody();
            loops.resumePins(pinned);
        }
    }

    /// Returns whether `body` holds a `return`: one of its own, since the walk does not enter nested lambdas.
    private static boolean holdsReturn(BoundBlock body) {
        var found = new boolean[1];
        var walker = new BoundTreeWalker(
                statement -> found[0] |= statement instanceof BoundStatement.Return, expression -> {});
        walker.walk(new BoundStatement.BlockStatement(body));
        return found[0];
    }

    /// Declares in `statements` the result locals of `call`, a search: `any`'s `found`, or an `Option`'s scalars,
    /// `None`; returns them.
    private List<LocalVariable> resultsOf(
            BoundExpression.CollectionCall call, List<BoundStatement> statements, SourceSpan span) {
        if (call.member() != CollectionMember.ANY) {
            return collections.optionResults((OptionType) call.type(), statements, span);
        }
        var found = new LocalVariable(FOUND_NAME, BuiltinType.BOOL, LocalKind.HIDDEN, span);
        statements.add(
                new BoundStatement.VariableDeclaration(found, new BoundExpression.BooleanLiteral(false, span), span));
        return List.of(found);
    }

    /// Returns the statements that set the results of `call`, a search, to its match at `counter`: `any`'s `true`,
    /// `indexWhere`'s `Some(counter)`, or `find`'s `Some` of the element, its counted scalars retained into
    /// `owners`.
    private List<BoundStatement> matchOf(
            BoundExpression.CollectionCall call,
            List<LocalVariable> results,
            List<@Nullable LocalVariable> owners,
            LocalVariable storage,
            LocalVariable counter,
            SourceSpan span) {
        var index = RuntimeCalls.read(counter, span);
        if (call.member() == CollectionMember.ANY) {
            var found = new BoundExpression.BooleanLiteral(true, span);
            return new ArrayList<>(List.of(new BoundStatement.Assignment(results.getFirst(), found, span)));
        }
        var option = (OptionType) call.type();
        if (call.member() == CollectionMember.FIND) {
            var columns = collections.columnsOf(option.valueType());
            return new ArrayList<>(collections.someOf(
                    option, results, owners, RuntimeCalls.read(storage, span), columns, index, span));
        }
        var slot = layouts.fieldSlots(option, BuiltinVariants.SOME_TAG, 0).getFirst();
        var some = RuntimeCalls.integer(BuiltinVariants.SOME_TAG, span);
        return new ArrayList<>(List.of(
                new BoundStatement.Assignment(results.getFirst(), some, span),
                new BoundStatement.Assignment(results.get(slot), index, span)));
    }

    private static BoundExpression unitBlock(List<BoundStatement> statements, boolean completes, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, completes, span), BuiltinType.UNIT);
    }

    private static BoundExpression neverBlock(List<BoundStatement> statements, Type type, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), type);
    }

    /// What each element is passed to: a lambda to inline, or the hidden local holding a function value.
    private record Callee(
            @Nullable LambdaSymbol inlined, @Nullable LocalVariable function) {}

    /// An inlined body that holds a `return`: the one-shot loop each `return` leaves, and the local it stores its
    /// value into.
    private record InlinedBody(LoopTarget target, LocalVariable result) {}
}
