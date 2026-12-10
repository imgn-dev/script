package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Lowers the loops without `var` over arrays and lists (milestone 5 design 2.6, loops; 3.1 rule 6; 5.2) into
/// [BoundStatement.CollectionLoop]s, each in an operation frame of its own whose later code is the loop's body.
///
/// The loop iterates the value its collection has when it begins, so its storage must not change while it runs:
///
/// - an owned value (a call's result, a literal, an element read through its source) is held by its counted hidden
///   local, which the frame releases at the loop's exits (R4);
/// - a `let` local, a parameter or a loop variable (or a field of one, at any depth) cannot change during the loop,
///   nor can the empty storage: the loop takes nothing;
/// - a `var` local (or a field of one) is protected when the body changes that local (R3): its storage then gains a
///   holder, so a change of the local copies first;
/// - a module variable (or a field of one) is protected when the body may have an effect outside its locals.
///
/// Each iteration copies the scalars of the element that the body reads into the element variable's scalar locals,
/// borrowed from the iterated storage, which the above keeps unchanged; the index variable is the loop's counter.
/// The frame's end, which `break` reaches through the loop's exit and `return` and outer jumps through their
/// cleanup, releases the owned value and undoes the protection.
final class CollectionLoops {

    private static final String STORAGE_NAME = "storage";

    private static final String INDEX_NAME = "index";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;

    CollectionLoops(
            Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames, CollectionLowering collections) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.collections = collections;
    }

    /// Returns the statements `loop` becomes: its collection evaluated into the local the loop iterates, protected
    /// if it must be, then the loop, then the end of its frame.
    List<BoundStatement> lower(BoundStatement.CollectionFor loop) {
        var span = loop.span();
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var storage = iteratedStorage(loop, statements);
        if (storage != null) {
            var index = loop.index();
            var counter =
                    index == null ? new LocalVariable(INDEX_NAME, BuiltinType.I32, LocalKind.HIDDEN, span) : index;
            var body = lowerBody(loop, storage, counter);
            statements.add(new BoundStatement.CollectionLoop(loop.target(), storage, counter, body, span));
        }
        return frames.closeStatements(frame, statements);
    }

    /// Adds to `statements` the evaluation of the collection of `loop` and returns the local holding its storage,
    /// or `null` when the evaluation cannot complete normally.
    private @Nullable LocalVariable iteratedStorage(
            BoundStatement.CollectionFor loop, List<BoundStatement> statements) {
        var collection = loop.collection();
        var value = collections.value(collection);
        statements.addAll(value.prelude());
        if (!value.completes()) {
            return null;
        }
        var owner = value.owner();
        return owner != null ? owner : borrowedStorage(loop, value, statements);
    }

    /// Adds to `statements` what holds `value`, the borrowed value of the collection of `loop`, and returns the local
    /// holding its storage: protected when R3 says so, its version recorded with the borrow checker.
    private LocalVariable borrowedStorage(
            BoundStatement.CollectionFor loop, CollectionLowering.Value value, List<BoundStatement> statements) {
        var collection = loop.collection();
        var span = collection.span();
        var protect = isProtected(collection, value.source(), loop.body());
        if (protect || frames.borrowChecks()) {
            return frames.capture(value.read(), protect, frames.borrowChecks(), statements, span);
        }
        if (value.read() instanceof BoundExpression.LocalRead read && isImmutable(read.variable())) {
            return read.variable();
        }
        var local = new LocalVariable(STORAGE_NAME, collection.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(local, value.read(), span));
        return local;
    }

    /// Returns whether R3 protects the collection of a loop over `collection`, borrowed from `source`, whose body is
    /// `body`: a `var` local the body changes, or a module variable when the body may have an effect.
    private static boolean isProtected(BoundExpression collection, Protections.Source source, BoundBlock body) {
        return switch (source) {
            case OWNED, STABLE -> false;
            case VAR_LOCAL ->
                Protections.bodyChanges(body, ((BoundExpression.LocalRead) Protections.rootOf(collection)).variable());
            case SHARED -> Protections.bodyHasEffect(body);
        };
    }

    /// Returns whether nothing but the loop of its declaration assigns `variable`, so that the loop may iterate the
    /// storage it holds directly.
    private static boolean isImmutable(LocalVariable variable) {
        var kind = variable.kind();
        return kind == LocalKind.LET
                || kind == LocalKind.PARAMETER
                || kind == LocalKind.LOOP_VARIABLE
                || kind == LocalKind.HIDDEN
                || kind == LocalKind.OWNED;
    }

    /// Returns the lowered body of `loop`, which iterates `storage` with `index`, preceded by the copy of each scalar
    /// of the element that the body reads into the element variable's scalar locals.
    private BoundBlock lowerBody(BoundStatement.CollectionFor loop, LocalVariable storage, LocalVariable index) {
        var body = lowerer.lowerBlock(loop.body());
        var element = loop.element();
        if (element == null) {
            return body;
        }
        var type = (CollectionType) loop.collection().type();
        var targets = Layouts.isCompound(element.type()) ? expansion.scalarsOf(element) : List.of(element);
        var read = readLocals(body);
        var columns = collections.columnsOf(type.elementType());
        var statements = new ArrayList<BoundStatement>();
        var span = loop.span();
        for (var position = 0; position < targets.size(); position++) {
            var target = targets.get(position);
            if (read.contains(target)) {
                var column = CollectionLowering.columnRead(
                        RuntimeCalls.read(storage, span),
                        columns,
                        position,
                        RuntimeCalls.read(index, span),
                        false,
                        target.type(),
                        span);
                statements.add(new BoundStatement.VariableDeclaration(target, column, span));
            }
        }
        statements.addAll(body.statements());
        return new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
    }

    /// Returns the locals that `body`, lowered, reads: in expressions, and as the scrutinee of a lowered `match`.
    private static Set<LocalVariable> readLocals(BoundBlock body) {
        Set<LocalVariable> read = Collections.newSetFromMap(new IdentityHashMap<>());
        var walker = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.LoweredMatch match) {
                        read.addAll(match.scrutinee());
                    }
                },
                expression -> {
                    if (expression instanceof BoundExpression.LocalRead local) {
                        read.add(local.variable());
                    }
                });
        walker.walk(new BoundStatement.BlockStatement(body));
        return read;
    }
}
