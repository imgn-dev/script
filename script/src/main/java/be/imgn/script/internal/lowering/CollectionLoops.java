package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.ElementPlace;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Lowers the loops over arrays and lists (milestone 5 design 2.6, loops; 3.1 rules 2, 4 and 6; 5.2) into
/// [BoundStatement.CollectionLoop]s, each in an operation frame of its own whose later code is the loop's body.
///
/// A loop without `var` iterates the value its collection has when it begins, so its storage must not change while
/// it runs:
///
/// - an owned value (a call's result, a literal, an element read through its source) is held by its counted hidden
///   local, which the frame releases at the loop's exits (R4);
/// - a `let` local, a parameter or a loop variable (or a field of one, at any depth) cannot change during the loop,
///   nor can the empty storage: the loop takes nothing;
/// - a `var` local (or a field of one) is protected when the body changes that local (R3): its storage then gains a
///   holder, so a change of the local copies first;
/// - a module variable or a `for var` alias (or a field of one) is protected when the body may have an effect.
///
/// Each iteration copies the scalars of the element that the body reads into the element variable's scalar locals,
/// borrowed from the iterated storage, which the above keeps unchanged; the index variable is the loop's counter.
///
/// A loop without `var` written in the body of `for var` loops of the same function first compares its storage with
/// those they pinned: when it is one of them, the loop is **live** (rule 4): it takes nothing, reads each element as
/// the enclosing alias writes leave it, and retains the collections its element variable holds at the start of each
/// iteration, releasing them at its end and at every exit (R5), since an alias write may replace them.
///
/// A `for var` loop reads its place without resolving it, and ends there when the collection is empty; otherwise it
/// resolves its place (design 2.4) and pins each collection on its path, root first. Its element is an alias
/// ([Aliases]): the body reads and writes it in place at the loop's counter.
///
/// The frame's end, which `break` reaches through the loop's exit and `return` and outer jumps through their
/// cleanup, releases the owned value and undoes the protection or the pins.
final class CollectionLoops {

    private static final String STORAGE_NAME = "storage";

    private static final String INDEX_NAME = "index";

    private static final String HELD_NAME = "held";

    /// Joins an alias's name and `index` in the name of its loop's counter, which a debugger shows (design 5.2).
    private static final String INDEX_SUFFIX = "$index";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;

    /// The storages each enclosing `for var` loop of the function being lowered pinned, the innermost loop first.
    private final Deque<List<LocalVariable>> pinnedByLoops = new ArrayDeque<>();

    CollectionLoops(
            Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames, CollectionLowering collections) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.collections = collections;
    }

    /// Returns the statements `loop` becomes: its collection evaluated into the local the loop iterates, protected
    /// or pinned if it must be, then the loop, then the end of its frame.
    List<BoundStatement> lower(BoundStatement.CollectionFor loop) {
        var place = loop.place();
        return place == null ? lowerSnapshot(loop) : lowerForVar(loop, place);
    }

    private List<BoundStatement> lowerSnapshot(BoundStatement.CollectionFor loop) {
        var span = loop.span();
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var iterated = iteratedStorage(loop, statements);
        if (iterated != null) {
            var counter = counterOf(loop, null);
            var body = lowerBody(loop, iterated, counter);
            statements.add(new BoundStatement.CollectionLoop(loop.target(), iterated.storage(), counter, body, span));
        }
        return frames.closeStatements(frame, statements);
    }

    /// Returns the counter of `loop`: its index variable, or a local of its own, named after `alias` if the loop
    /// has one, so that a debugger finds the element an alias is.
    private static LocalVariable counterOf(BoundStatement.CollectionFor loop, @Nullable LocalVariable alias) {
        var index = loop.index();
        if (index != null) {
            return index;
        }
        var span = loop.span();
        return alias == null
                ? new LocalVariable(INDEX_NAME, BuiltinType.I32, LocalKind.HIDDEN, span)
                : new LocalVariable(alias.name() + INDEX_SUFFIX, BuiltinType.I32, LocalKind.LOOP_VARIABLE, span);
    }

    /// Adds to `statements` the evaluation of the collection of `loop` and returns what the loop iterates, or `null`
    /// when the evaluation cannot complete normally.
    private @Nullable Iterated iteratedStorage(BoundStatement.CollectionFor loop, List<BoundStatement> statements) {
        var collection = loop.collection();
        var value = collections.value(collection);
        statements.addAll(value.prelude());
        if (!value.completes()) {
            return null;
        }
        var owner = value.owner();
        return owner != null ? new Iterated(owner, null) : borrowedStorage(loop, value, statements);
    }

    /// Adds to `statements` what holds `value`, the borrowed value of the collection of `loop`, and returns what the
    /// loop iterates: the storage protected when R3 says so, its version recorded with the borrow checker, or, in
    /// the body of `for var` loops pinning storages of its type, tested for being one of them first.
    private Iterated borrowedStorage(
            BoundStatement.CollectionFor loop, CollectionLowering.Value value, List<BoundStatement> statements) {
        var collection = loop.collection();
        var span = collection.span();
        var protect = isProtected(collection, value.source(), loop.body());
        var pinned = pinnedOfType((CollectionType) collection.type());
        if (!pinned.isEmpty()) {
            var capture = frames.captureLive(value.read(), protect, pinned, statements, span);
            return new Iterated(capture.held(), capture.live());
        }
        if (protect || frames.borrowChecks()) {
            return new Iterated(frames.capture(value.read(), protect, frames.borrowChecks(), statements, span), null);
        }
        if (value.read() instanceof BoundExpression.LocalRead read && isImmutable(read.variable())) {
            return new Iterated(read.variable(), null);
        }
        var local = new LocalVariable(STORAGE_NAME, collection.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(local, value.read(), span));
        return new Iterated(local, null);
    }

    /// Returns the storages that the enclosing `for var` loops pinned whose elements are of the type of `type`'s:
    /// those a loop over a collection of `type` may iterate live.
    private List<LocalVariable> pinnedOfType(CollectionType type) {
        var pinned = new ArrayList<LocalVariable>();
        for (var storages : pinnedByLoops) {
            for (var storage : storages) {
                if (storage.type() instanceof CollectionType other
                        && other.elementType().equals(type.elementType())) {
                    pinned.add(storage);
                }
            }
        }
        return pinned;
    }

    /// Returns whether R3 protects the collection of a loop over `collection`, borrowed from `source`, whose body is
    /// `body`: a `var` local the body changes, or a module variable or an alias when the body may have an effect.
    private static boolean isProtected(BoundExpression collection, Protections.Source source, BoundBlock body) {
        return switch (source) {
            case OWNED, STABLE -> false;
            case VAR_LOCAL ->
                Protections.bodyChanges(body, ((BoundExpression.LocalRead) Protections.rootOf(collection)).variable());
            case SHARED -> Protections.bodyHasEffect(body);
        };
    }

    /// Returns whether nothing but the loop of its declaration assigns `variable`, so that the loop may iterate the
    /// storage it holds directly. A `for var` alias is not one: it is an element of a collection.
    private static boolean isImmutable(LocalVariable variable) {
        var kind = variable.kind();
        return kind == LocalKind.LET
                || kind == LocalKind.PARAMETER
                || kind == LocalKind.LOOP_VARIABLE
                || kind == LocalKind.HIDDEN
                || kind == LocalKind.OWNED;
    }

    /// Returns the lowered body of `loop`, which iterates `iterated` with `index`, preceded by the copy of each
    /// scalar of the element that the body reads into the element variable's scalar locals. In a loop that may be
    /// live, each collection copied is retained when the loop is live, and released at the end of the iteration.
    private BoundBlock lowerBody(BoundStatement.CollectionFor loop, Iterated iterated, LocalVariable index) {
        var body = lowerer.lowerBlock(loop.body());
        var element = loop.element();
        if (element == null) {
            return body;
        }
        var storage = iterated.storage();
        var type = (CollectionType) loop.collection().type();
        var targets = Layouts.isCompound(element.type()) ? expansion.scalarsOf(element) : List.of(element);
        var read = readLocals(body);
        var columns = collections.columnsOf(type.elementType());
        var statements = new ArrayList<BoundStatement>();
        var held = new ArrayList<LocalVariable>();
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
                var live = iterated.live();
                if (live != null && target.type() instanceof CollectionType) {
                    held.add(retainWhenLive(target, live, statements, span));
                }
            }
        }
        statements.addAll(body.statements());
        if (body.completesNormally()) {
            for (var owned : held) {
                statements.add(RuntimeCalls.release(owned, span));
            }
        }
        return new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
    }

    /// Adds to `statements` the retain of the collection `target` holds when `live` is `true`, into a counted local
    /// that `target` then reads, so that an alias write replacing the element's collection cannot release it while
    /// the iteration reads it (R5); returns that counted local, which holds `null` when the loop is not live.
    private static LocalVariable retainWhenLive(
            LocalVariable target, LocalVariable live, List<BoundStatement> statements, SourceSpan span) {
        var owned = new LocalVariable(HELD_NAME, target.type(), LocalKind.OWNED, span);
        var retain = new BoundStatement.Assignment(owned, RuntimeCalls.retain(RuntimeCalls.read(target, span)), span);
        var reread = new BoundStatement.Assignment(target, RuntimeCalls.read(owned, span), span);
        var block = new BoundBlock(List.of(retain, reread), null, true, span);
        statements.add(
                new BoundStatement.If(List.of(new BoundIfArm(RuntimeCalls.read(live, span), block)), null, true, span));
        return owned;
    }

    /// Returns the statements of `loop`, a `for var` loop over `place`: the place read without resolving it, each
    /// index evaluated once and checked; when the collection is not empty, the place resolved and each collection
    /// on its path pinned, root first, then the loop, whose alias is the element at its counter.
    private List<BoundStatement> lowerForVar(BoundStatement.CollectionFor loop, ElementPlace place) {
        var span = loop.span();
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var places = collections.places();
        var indices = places.indices(place, statements);
        if (indices != null) {
            var collection = places.readCollection(place, indices, statements, span);
            var entry = new ArrayList<BoundStatement>();
            var pinned = new ArrayList<LocalVariable>();
            for (var resolved : places.resolvePath(place, indices, entry, span)) {
                pinned.add(((BoundExpression.LocalRead) resolved).variable());
                entry.add(frames.pin(resolved));
            }
            var storage = pinned.getLast();
            var alias = loop.element();
            var counter = counterOf(loop, alias);
            var body = lowerAliasBody(loop, alias, storage, counter, pinned);
            entry.add(new BoundStatement.CollectionLoop(loop.target(), storage, counter, body, span));
            var length = CollectionLowering.lengthOf(collection, span);
            var notEmpty = new BoundExpression.Binary(
                    BoundBinaryOperator.I32_GREATER,
                    length,
                    RuntimeCalls.integer(0, span),
                    BuiltinType.BOOL,
                    span,
                    span);
            statements.add(new BoundStatement.If(
                    List.of(new BoundIfArm(notEmpty, new BoundBlock(entry, null, true, span))), null, true, span));
        }
        return frames.closeStatements(frame, statements);
    }

    /// Returns the lowered body of a `for var` loop, whose alias, if any, is the element of `storage` at `counter`,
    /// and in whose body the loops over `pinned` may be live.
    private BoundBlock lowerAliasBody(
            BoundStatement.CollectionFor loop,
            @Nullable LocalVariable alias,
            LocalVariable storage,
            LocalVariable counter,
            List<LocalVariable> pinned) {
        var type = (CollectionType) loop.collection().type();
        var aliases = collections.aliases();
        if (alias != null) {
            aliases.bind(alias, new Aliases.Alias(storage, counter, collections.columnsOf(type.elementType())));
        }
        pinnedByLoops.push(pinned);
        try {
            return lowerer.lowerBlock(loop.body());
        } finally {
            pinnedByLoops.pop();
            if (alias != null) {
                aliases.unbind(alias);
            }
        }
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

    /// What a loop without `var` iterates: the local holding its storage, and, for a loop that may be live, the
    /// `bool` local holding whether it is.
    private record Iterated(LocalVariable storage, @Nullable LocalVariable live) {}
}
