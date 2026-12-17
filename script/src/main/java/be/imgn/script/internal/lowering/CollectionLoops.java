package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CoroutineFrameLayout.FrameRole;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.ElementPlace;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.MapType;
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
/// iteration, releasing them at its end and at every exit (R5), since an alias write may replace them. An element
/// read through literal or local indices is read in place for that test and retained only when the loop is not
/// live; any other element read is retained first, which copies a pinned storage.
///
/// A loop without `var` of a coroutine whose body suspends (milestone 10 design 4.4) cannot keep a protection or
/// a borrow across a suspension, when other code runs: it **holds** its collection instead, an owned value as it is
/// and any other retained into an owned hidden local, so that a change by others copies first; its held collection,
/// its counter, and its element and key variables are frame variables. Each iteration copies every scalar of the
/// element and the key, retaining the counted ones, which its end, `break`, `continue` and `return` release.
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

    /// Hides the storages the enclosing `for var` loops pinned, so that no loop of code lowered until
    /// [#resumePins(List)] is live (milestone 6 design 4.2: the body of an inlined lambda is other code for M5 3.1
    /// rule 4), and returns them, innermost loop first.
    List<List<LocalVariable>> suspendPins() {
        var pinned = new ArrayList<>(pinnedByLoops);
        pinnedByLoops.clear();
        return pinned;
    }

    /// Restores `pinned`, the storages [#suspendPins()] hid.
    void resumePins(List<List<LocalVariable>> pinned) {
        pinnedByLoops.clear();
        pinnedByLoops.addAll(pinned);
    }

    /// Returns the statements `loop` becomes: its collection evaluated into the local the loop iterates, protected
    /// or pinned if it must be, then the loop, then the end of its frame.
    List<BoundStatement> lower(BoundStatement.CollectionFor loop) {
        var place = loop.place();
        if (place != null) {
            return lowerForVar(loop, place);
        }
        var coroutine = lowerer.coroutineFrames();
        return coroutine != null && CoroutineFrames.suspends(loop.body())
                ? lowerHeld(loop, coroutine)
                : lowerSnapshot(loop);
    }

    /// Returns the statements of `loop`, a loop without `var` of the coroutine whose frame variables are
    /// `coroutine`, whose body suspends (milestone 10 design 4.4): it takes no pin-stack entry, but holds its
    /// collection in an owned hidden local, retained if borrowed (a copy if pinned), so that it iterates a
    /// snapshot that no change reaches across suspensions. Its held collection, its counter, and its element and
    /// key variables, which copy every scalar and own their counted ones, are frame variables.
    private List<BoundStatement> lowerHeld(BoundStatement.CollectionFor loop, CoroutineFrames coroutine) {
        var span = loop.span();
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var collection = loop.collection();
        var value = collections.value(collection);
        statements.addAll(value.prelude());
        if (value.completes()) {
            var held = value.owner();
            if (held == null) {
                held = frames.ownedTemp(collection.type(), span);
                statements.add(new BoundStatement.Assignment(held, RuntimeCalls.retain(value.read()), span));
            }
            var counter = counterOf(loop, null);
            var isMap = collection.type() instanceof MapType;
            coroutine.enterBlock();
            var ordinal = coroutine.nextOrdinal();
            coroutine.declareHidden(held, ordinal, FrameRole.PLAIN, null);
            var counterRole = isMap ? FrameRole.ENTRY_INDEX : FrameRole.INDEX;
            if (counter.isHidden()) {
                coroutine.declareHidden(counter, ordinal, counterRole, held);
            } else {
                coroutine.declare(counter, counterRole, held);
            }
            var key = loop.index();
            if (isMap && key != null) {
                coroutine.declare(key);
            }
            var element = loop.element();
            if (element != null) {
                coroutine.declare(element);
            }
            var body = lowerHeldBody(loop, held, counter);
            coroutine.exitBlock();
            statements.add(new BoundStatement.CollectionLoop(loop.target(), held, counter, body, span));
        }
        return frames.closeStatements(frame, statements);
    }

    /// Returns the lowered body of `loop`, a suspending loop over the collection `held` holds with `counter`:
    /// every scalar of its key and element copied into its variables, each counted one retained, then the body,
    /// then the release of those counted ones, which a `break`, a `continue` and a `return` release too.
    private BoundBlock lowerHeldBody(BoundStatement.CollectionFor loop, LocalVariable held, LocalVariable counter) {
        var body = lowerer.lowerBlock(loop.body());
        var span = loop.span();
        var statements = new ArrayList<BoundStatement>();
        var owned = new ArrayList<LocalVariable>();
        var key = loop.index();
        if (loop.collection().type() instanceof MapType map && key != null) {
            var columns = ColumnLayout.ofMap(map, expansion.layouts()).keyLayout();
            copyScalars(scalarLocalsOf(key), columns, held, counter, statements, owned, span);
        }
        var element = loop.element();
        if (element != null) {
            var columns = collections.elementColumns(
                    (CollectionType) loop.collection().type());
            copyScalars(scalarLocalsOf(element), columns, held, counter, statements, owned, span);
        }
        statements.addAll(body.statements());
        if (body.completesNormally()) {
            for (var local : owned) {
                statements.add(RuntimeCalls.release(local, span));
            }
        }
        return new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
    }

    /// Adds to `statements` the copy of each scalar of the entry at `counter` of the storage `held` holds, laid out
    /// by `columns`, into `targets`, each counted one retained, and adds those to `owned`.
    private static void copyScalars(
            List<LocalVariable> targets,
            ColumnLayout columns,
            LocalVariable held,
            LocalVariable counter,
            List<BoundStatement> statements,
            List<LocalVariable> owned,
            SourceSpan span) {
        for (var position = 0; position < targets.size(); position++) {
            var target = targets.get(position);
            BoundExpression column = CollectionLowering.columnRead(
                    RuntimeCalls.read(held, span),
                    columns,
                    position,
                    RuntimeCalls.read(counter, span),
                    false,
                    target.type(),
                    span);
            if (target.isCounted()) {
                column = RuntimeCalls.retain(column);
                owned.add(target);
            }
            statements.add(new BoundStatement.VariableDeclaration(target, column, span));
        }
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

    /// Returns the counter of `loop`: its index variable, or a local of its own (always for a map, whose counter runs
    /// over its entries and whose index variable is its key), named after `alias` if the loop has one, so that a
    /// debugger finds the element an alias is.
    private static LocalVariable counterOf(BoundStatement.CollectionFor loop, @Nullable LocalVariable alias) {
        var index = loop.index();
        if (index != null && !(loop.collection().type() instanceof MapType)) {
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
        var pinned = pinnedOfType((CollectionType) collection.type());
        var element = pinned.isEmpty() ? null : elementPlaceOf(collection);
        if (element != null) {
            return elementStorage(element, pinned, statements, collection.span());
        }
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

    /// Returns the place `collection` reads if it reaches an element of a collection from a variable, through
    /// indices that are literals or reads of locals, so that reading it after evaluating them changes nothing:
    /// what a loop nested in a `for var` may iterate live. Otherwise returns `null`, and the element is read as a
    /// value, retained, which copies a pinned storage.
    private static @Nullable ElementPlace elementPlaceOf(BoundExpression collection) {
        var steps = new ArrayDeque<PlaceStep>();
        var root = collection;
        var throughElement = false;
        while (true) {
            if (root instanceof BoundExpression.ElementRead read && isPlainIndex(read.index())) {
                steps.addFirst(new PlaceStep.ElementStep(
                        (CollectionType) read.collection().type(), read.index()));
                root = read.collection();
                throughElement = true;
            } else if (root instanceof BoundExpression.FieldRead read) {
                steps.addFirst(new PlaceStep.FieldStep(read.field()));
                root = read.target();
            } else {
                break;
            }
        }
        var placeRoot = switch (root) {
            case BoundExpression.LocalRead read -> new FieldPlace.PlaceRoot.LocalRoot(read.variable());
            case BoundExpression.ModuleVariableRead read ->
                new FieldPlace.PlaceRoot.ModuleVariableRoot(read.variable());
            case BoundExpression.HostArrayRead read ->
                new FieldPlace.PlaceRoot.HostArrayRoot(read.path(), read.signature());
            default -> null;
        };
        return placeRoot == null || !throughElement
                ? null
                : new ElementPlace(placeRoot, List.copyOf(steps), collection.type());
    }

    private static boolean isPlainIndex(BoundExpression index) {
        return index instanceof BoundExpression.IntegerLiteral || index instanceof BoundExpression.LocalRead;
    }

    /// Adds to `statements` the read of the collection at `place`, without retaining it, and the identity test
    /// against `pinned`: a live loop iterates it as it is, any other retains it, which copies it if a caller's
    /// `for var` pins it; returns what the loop iterates, or `null` when an index cannot complete normally.
    private @Nullable Iterated elementStorage(
            ElementPlace place, List<LocalVariable> pinned, List<BoundStatement> statements, SourceSpan span) {
        var places = collections.places();
        var indices = places.indices(place, statements);
        if (indices == null) {
            return null;
        }
        var read = places.readCollection(place, indices, statements, span);
        var capture = frames.captureElement(read, pinned, statements, span);
        return new Iterated(capture.held(), capture.live());
    }

    /// Returns the storages that the enclosing `for var` loops pinned whose elements are of the type of `type`'s:
    /// those a loop over a collection of `type` may iterate live.
    private List<LocalVariable> pinnedOfType(CollectionType type) {
        var pinned = new ArrayList<LocalVariable>();
        for (var storages : pinnedByLoops) {
            for (var storage : storages) {
                if (storage.type() instanceof CollectionType other && sameStorages(other, type)) {
                    pinned.add(storage);
                }
            }
        }
        return pinned;
    }

    /// Returns whether collections of types `first` and `second` can share storages: arrays and lists of the same
    /// element type, or maps of the same type.
    private static boolean sameStorages(CollectionType first, CollectionType second) {
        if (first instanceof MapType || second instanceof MapType) {
            return first.equals(second);
        }
        return first.elementType().equals(second.elementType());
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
                || kind == LocalKind.CAPTURE
                || kind == LocalKind.LOOP_VARIABLE
                || kind == LocalKind.HELD_LOOP_VARIABLE
                || kind == LocalKind.HIDDEN
                || kind == LocalKind.OWNED;
    }

    /// Returns the lowered body of `loop`, which iterates `iterated` with `index`, preceded by the copy of each
    /// scalar of the element that the body reads into the element variable's scalar locals. In a loop that may be
    /// live, each collection copied is retained when the loop is live, and released at the end of the iteration.
    private BoundBlock lowerBody(BoundStatement.CollectionFor loop, Iterated iterated, LocalVariable index) {
        var body = lowerer.lowerBlock(loop.body());
        var storage = iterated.storage();
        var type = (CollectionType) loop.collection().type();
        var read = readLocals(body);
        var span = loop.span();
        var statements = new ArrayList<BoundStatement>(keyCopies(loop, storage, index, read));
        var element = loop.element();
        if (element == null) {
            statements.addAll(body.statements());
            return new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
        }
        var targets = scalarLocalsOf(element);
        var columns = collections.elementColumns(type);
        var held = new ArrayList<LocalVariable>();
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
                if (live != null && target.type() instanceof CountedType) {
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
            var path = aliasPath(loop, pinned);
            aliases.bind(alias, new Aliases.Alias(storage, counter, collections.elementColumns(type), path));
        }
        pinnedByLoops.push(pinned);
        try {
            var body = lowerer.lowerBlock(loop.body());
            var statements = new ArrayList<BoundStatement>(keyCopies(loop, storage, counter, readLocals(body)));
            statements.addAll(body.statements());
            return new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
        } finally {
            pinnedByLoops.pop();
            if (alias != null) {
                aliases.unbind(alias);
            }
        }
    }

    /// Returns the storages on the whole path of the element of `loop`, a `for var` loop that pinned `pinned`,
    /// root first: when its place is rooted at the alias of an enclosing loop, that alias's path comes first.
    private List<LocalVariable> aliasPath(BoundStatement.CollectionFor loop, List<LocalVariable> pinned) {
        var path = new ArrayList<LocalVariable>();
        var place = loop.place();
        if (place != null && place.root() instanceof FieldPlace.PlaceRoot.LocalRoot(var root)) {
            var enclosing = collections.aliases().of(root);
            if (enclosing != null) {
                path.addAll(enclosing.path());
            }
        }
        path.addAll(pinned);
        return path;
    }

    /// Returns the statements that copy the key of the entry at `counter` of `storage` into the scalar locals of the
    /// key variable of `loop`, a loop over a map, that `read` holds; none for a loop over an array or a list, or
    /// without a key variable. Keys are never aliases (design 1.5).
    private List<BoundStatement> keyCopies(
            BoundStatement.CollectionFor loop, LocalVariable storage, LocalVariable counter, Set<LocalVariable> read) {
        var statements = new ArrayList<BoundStatement>();
        var key = loop.index();
        if (!(loop.collection().type() instanceof MapType map) || key == null) {
            return statements;
        }
        var columns = ColumnLayout.ofMap(map, expansion.layouts()).keyLayout();
        var targets = scalarLocalsOf(key);
        var span = loop.span();
        for (var position = 0; position < targets.size(); position++) {
            var target = targets.get(position);
            if (read.contains(target)) {
                var column = CollectionLowering.columnRead(
                        RuntimeCalls.read(storage, span),
                        columns,
                        position,
                        RuntimeCalls.read(counter, span),
                        false,
                        target.type(),
                        span);
                statements.add(new BoundStatement.VariableDeclaration(target, column, span));
            }
        }
        return statements;
    }

    /// Returns the scalar locals of `variable`: those it is taken apart into, or itself for a scalar type.
    private List<LocalVariable> scalarLocalsOf(LocalVariable variable) {
        return Layouts.isCompound(variable.type()) ? expansion.scalarsOf(variable) : List.of(variable);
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
