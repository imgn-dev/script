package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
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
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Takes apart the expressions on arrays and lists and the stores of collection values (milestone 5 design 2.6,
/// 5.1, 5.4), inside the one lowering walk: every collection value is classified owned or borrowed (2.3,
/// [Protections.Source]); stores move owned values and retain borrowed ones (R1), consumers release owned values
/// when their use ends (R4, through [OwnershipFrames]), and borrowed operands are protected where R3 says.
///
/// Element reads become [BoundExpression.ColumnRead]s of the element's columns (design 4.1), literals the creation
/// of a storage and its column writes, and changes of places the resolution and writes of [ElementPlaces].
final class CollectionLowering {

    private static final String STORAGE_NAME = "storage";

    private static final String INDEX_NAME = "index";

    private static final String LENGTH_NAME = "length";

    private static final String OLD_NAME = "old";

    private static final String RETURNED_NAME = "returned";

    private static final String RESULT_NAME = "result";

    private static final String VALUE_NAME = "value";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final Layouts layouts;
    private final Aliases aliases;
    private final ElementPlaces places;
    private final CollectionLoops loops;
    private final MapLowering maps;
    private final CollectionHelperCalls helperCalls;
    private final FunctionMembers functionMembers;

    /// Whether the body being lowered handles collections: its exits then release what they leave. A stack, since
    /// the initialiser of a compound module variable is lowered in the middle of the module's statements.
    private final Deque<Boolean> counting = new ArrayDeque<>();

    CollectionLowering(Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.layouts = expansion.layouts();
        this.aliases = new Aliases(layouts);
        this.places = new ElementPlaces(lowerer, expansion, frames, this);
        this.loops = new CollectionLoops(lowerer, expansion, frames, this);
        this.maps = new MapLowering(lowerer, expansion, frames, this);
        this.helperCalls = new CollectionHelperCalls(lowerer, frames);
        this.functionMembers = new FunctionMembers(lowerer, expansion, frames, this);
    }

    OwnershipFrames frames() {
        return frames;
    }

    ElementPlaces places() {
        return places;
    }

    /// Returns the `for var` aliases whose loops are being lowered.
    Aliases aliases() {
        return aliases;
    }

    /// Returns the lowering of map lookups and literals.
    MapLowering maps() {
        return maps;
    }

    /// Returns the lowering of `==` and of text forms of collections.
    CollectionHelperCalls helperCalls() {
        return helperCalls;
    }

    /// Returns the lowering of loops over collections.
    CollectionLoops loops() {
        return loops;
    }

    /// Returns the lowering of the members that take a function, and of the sorts.
    FunctionMembers functionMembers() {
        return functionMembers;
    }

    /// Starts lowering a body: a function's, the module's statements, a snippet's, or an initialiser's.
    void enterBody(boolean handlesCollections) {
        counting.push(handlesCollections);
    }

    void exitBody() {
        counting.pop();
    }

    /// Returns whether the body being lowered handles collections, so that its exits release what they leave.
    boolean counting() {
        var top = counting.peek();
        return top != null && top;
    }

    /// Returns whether `body` handles collections: whether any expression in it is one this class lowers, or has a
    /// type that holds a collection.
    boolean handlesCollections(BoundBlock body) {
        var finder = new CollectionFinder(layouts);
        finder.walker.walk(new BoundStatement.BlockStatement(body));
        return finder.found;
    }

    /// Returns whether one of `statements` handles collections.
    boolean handlesCollections(List<BoundStatement> statements) {
        var finder = new CollectionFinder(layouts);
        for (var statement : statements) {
            finder.walker.walk(statement);
        }
        return finder.found;
    }

    /// Returns whether one of `operands` is of a type that holds a collection.
    boolean anyCollection(List<BoundExpression> operands) {
        for (var operand : operands) {
            if (layouts.holdsCounted(operand.type())) {
                return true;
            }
        }
        return false;
    }

    /// Returns the statements `statement` becomes when it stores, discards or leaves collection values, or `null`
    /// when it is not this class's: a declaration or an assignment of a counted local or of a module variable of a
    /// collection type, a discarded collection, a store in an element, and, in a body that handles collections,
    /// `return`, `break` and `continue`, which release what they leave (design 5.4 rule 4).
    @Nullable
    List<BoundStatement> lowerStatement(BoundStatement statement) {
        var local = lowerLocalStore(statement);
        if (local != null) {
            return local;
        }
        var shared = lowerSharedStore(statement);
        return shared != null ? shared : lowerExit(statement);
    }

    /// Returns the statements of a discarded collection, or of a declaration or an assignment of a counted local;
    /// `null` for any other statement.
    private @Nullable List<BoundStatement> lowerLocalStore(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Discarding discarding
            when discarding.value().type() instanceof CountedType -> discard(discarding.value());
            case BoundStatement.VariableDeclaration declaration
            when declaration.variable().isCounted() ->
                storeNew(declaration.variable(), declaration.initializer(), true);
            case BoundStatement.Assignment assignment
            when assignment.variable().isCounted() ->
                assign(assignment.variable(), assignment.value(), assignment.span());
            default -> null;
        };
    }

    /// Returns the statements of a declaration or an assignment of a collection module variable, or of a store in an
    /// element; `null` for any other statement.
    private @Nullable List<BoundStatement> lowerSharedStore(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.ModuleVariableDeclaration declaration
            when declaration.variable().type() instanceof CountedType -> declareModuleVariable(declaration);
            case BoundStatement.ModuleVariableAssignment assignment
            when assignment.variable().type() instanceof CountedType -> assignModuleVariable(assignment);
            case BoundStatement.ElementStore store -> places.store(store);
            default -> null;
        };
    }

    /// Returns the statements of a `return`, `break` or `continue` in a counting body, which release what they
    /// leave; `null` for any other statement.
    private @Nullable List<BoundStatement> lowerExit(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Return returnStatement
            when counting() && returnsNoCompound(returnStatement) -> lowerReturn(returnStatement);
            case BoundStatement.Break jump
            when counting() -> List.of(new BoundStatement.ExitCleanup(jump.target(), jump.span()), jump);
            case BoundStatement.Continue jump
            when counting() -> List.of(new BoundStatement.ExitCleanup(jump.target(), jump.span()), jump);
            default -> null;
        };
    }

    private static boolean returnsNoCompound(BoundStatement.Return returnStatement) {
        var value = returnStatement.value();
        return value == null || !Layouts.isCompound(value.type());
    }

    /// Returns the declaration of a module variable of a collection type: its cell holds the owned initial value.
    private List<BoundStatement> declareModuleVariable(BoundStatement.ModuleVariableDeclaration declaration) {
        var span = declaration.span();
        // The initialiser runs in a method of its own, so its frame ends inside it.
        var frame = frames.open(declaration.initializer().span());
        var value = frames.close(frame, movedOut(declaration.initializer()));
        if (!completes(value)) {
            return List.of(asStatement(value, span));
        }
        return List.of(new BoundStatement.ModuleVariableDeclaration(declaration.variable(), value, span));
    }

    /// Returns whether lowering `expression` is this class's: an expression on a collection, or a value of a
    /// collection type.
    static boolean handles(BoundExpression expression) {
        return expression instanceof BoundExpression.CollectionExpression
                || (expression.type() instanceof CountedType
                        && !(expression instanceof BoundExpression.ErrorExpression));
    }

    /// Lowers `expression`, which this class [handles][#handles], used as an operand of a scalar type, of `()` or of a
    /// collection type: a borrowed collection is protected if the operation holding it decided so.
    BoundExpression lower(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.ElementRead read when !(read.type() instanceof CountedType) -> scalarRead(read);
            case BoundExpression.CollectionCall call when !(call.type() instanceof CountedType) -> scalarCall(call);
            case BoundExpression.CollectionChange change
            when !(change.type() instanceof CountedType) -> scalarChange(change);
            case BoundExpression.CollectionText text -> helperCalls.text(text);
            case BoundExpression.PlaceValue value -> places.currentValue(value).getFirst();
            default -> operand(expression);
        };
    }

    /// Returns `call`, a call of a member whose result is a scalar: `length`, `contains` or `any`.
    private BoundExpression scalarCall(BoundExpression.CollectionCall call) {
        return switch (call.member()) {
            case LENGTH -> length(call);
            case CONTAINS -> maps.contains(call);
            case ANY -> functionMembers.search(call).scalarValue(call.type(), call.span());
            default -> throw new IllegalStateException("not a member with a scalar result: " + call.member());
        };
    }

    /// Returns `change`, a change of a place whose result holds no collection: a member that takes a function or a
    /// sort, or one that [ElementPlaces] lowers.
    private BoundExpression scalarChange(BoundExpression.CollectionChange change) {
        var member = change.member();
        return member.takesFunction() || member.reorders() ? functionMembers.change(change) : places.change(change);
    }

    /// Takes apart `expression`, an expression on a collection of a compound type: an element of a compound type,
    /// `get`, `removeLast`, `removeAt` or `swapRemove`, or the current value of a place.
    Expansion expand(BoundExpression.CollectionExpression expression) {
        return switch (expression) {
            case BoundExpression.ElementRead read ->
                readFields(read, 0, layouts.layoutOf(read.type()).scalarCount());
            case BoundExpression.CollectionCall call when call.member().searches() -> functionMembers.search(call);
            case BoundExpression.CollectionCall call ->
                call.receiver().type() instanceof MapType ? maps.get(call) : get(call);
            case BoundExpression.CollectionChange change
            when change.member() == CollectionMember.REMOVE_LAST -> places.removeLast(change);
            case BoundExpression.CollectionChange change
            when change.member() == CollectionMember.REMOVE -> places.remove(change);
            case BoundExpression.CollectionChange change -> places.removeAt(change);
            case BoundExpression.PlaceValue value ->
                lowerer.ownership().retainBorrowed(Expansion.of(places.currentValue(value)), value.type());
            default -> throw new IllegalStateException("not a compound value: " + expression);
        };
    }

    /// Returns `expression`, of a collection type, lowered as an operand: owned values held by a counted hidden local
    /// of the innermost frame, borrowed ones protected or checked as the operation holding them decided.
    BoundExpression operand(BoundExpression expression) {
        var span = expression.span();
        var protect = frames.takeProtection(expression);
        var check = frames.takeCheck(expression);
        var value = value(expression);
        if (!value.completes() || value.source() == Protections.Source.OWNED || !(protect || check)) {
            return value.expression(span);
        }
        var statements = new ArrayList<>(value.prelude());
        var captured = frames.capture(value.read(), protect, check, statements, span);
        var read = RuntimeCalls.read(captured, span);
        return new BoundExpression.BlockValue(new BoundBlock(statements, read, true, span), expression.type());
    }

    /// Returns the value of `expression`, of a collection type: the statements that compute it, the expression that
    /// reads it, and whether it is owned.
    Value value(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.LocalRead read -> localValue(read);
            case BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _ -> Value.borrowed(expression, Protections.sourceOf(expression));
            case BoundExpression.CollectionExpression collection -> collectionValue(collection);
            case BoundExpression.FieldRead read -> fieldValue(read);
            case BoundExpression.BlockValue block -> blockValue(block);
            case BoundExpression.IfValue ifValue -> adopted(expansion.expand(ifValue), ifValue.type());
            case BoundExpression.MatchValue match -> adopted(expansion.expand(match), match.type());
            case BoundExpression.FunctionConstant _ -> Value.borrowed(expression, Protections.Source.STABLE);
            case BoundExpression.Lambda lambda -> lowerer.lambdas().create(lambda);
            case BoundExpression.ValueCall call -> callValue(call);
            case BoundExpression.Call _,
                    BoundExpression.OperatorCall _,
                    BoundExpression.UnaryOperatorCall _,
                    BoundExpression.JoinResult _ -> produced(lowerer.lowerOrdinary(expression));
            default -> retained(lowerer.lowerOrdinary(expression));
        };
    }

    /// The value of a local of a collection or function type: a `for var` alias's element, shared; a counted capture
    /// read in the body of a lambda compiled with the borrow checker, borrowed from the function value, which the
    /// call covers (milestone 6 design F6), after the check that it is unchanged since the value was created (plan
    /// refinement 10); any other local, borrowed.
    private Value localValue(BoundExpression.LocalRead read) {
        if (Aliases.isAliasRead(read)) {
            return Value.borrowed(aliases.readsOf(read).getFirst(), Protections.Source.SHARED);
        }
        var check = lowerer.lambdas().captureCheck(read.variable(), read.span());
        if (check != null) {
            return new Value(List.of(check), read, null, true, Protections.Source.STABLE, read.type());
        }
        return Value.borrowed(read, Protections.sourceOf(read));
    }

    /// Returns the value of `call`, a call through a function value of a counted type, owned; or, for a call of
    /// a direct lambda, the value of the call of its method (milestone 6 design 2.2).
    private Value callValue(BoundExpression.ValueCall call) {
        var direct = lowerer.lambdas().directCall(call);
        return direct != null ? value(direct) : produced(lowerer.lowerOrdinary(call));
    }

    /// Returns the value of `expression`, an expression on arrays and lists of a collection type.
    private Value collectionValue(BoundExpression.CollectionExpression expression) {
        return switch (expression) {
            case BoundExpression.EmptyCollection empty ->
                Value.borrowed(emptyStorage(empty), Protections.Source.STABLE);
            case BoundExpression.ListLiteral literal -> literal(literal);
            case BoundExpression.MapLiteral literal -> maps.literal(literal);
            case BoundExpression.FilledCollection filled -> filled(filled);
            case BoundExpression.ElementRead read -> collectionRead(read);
            case BoundExpression.CollectionCall call -> converted(call);
            case BoundExpression.CollectionChange change -> adopted(places.removeAt(change), change.type());
            case BoundExpression.PlaceValue _ -> retained(lowerer.lowerOrdinary(expression));
            case BoundExpression.CollectionText text ->
                throw new IllegalStateException("a text, not a collection: " + text);
        };
    }

    /// `array.toList()` or `list.toArray()`: the receiver's storage, shared (design 2.4), owned by a counted local of
    /// the result's type: an owned receiver moved into it, a borrowed one retained (R1).
    private Value converted(BoundExpression.CollectionCall call) {
        var span = call.span();
        var owned = owned(call.receiver());
        if (!owned.completes()) {
            return Value.never(owned.prelude(), call.type());
        }
        var owner = frames.ownedTemp(call.type(), span);
        var statements = new ArrayList<>(owned.prelude());
        statements.add(new BoundStatement.Assignment(owner, owned.read(), span));
        addClear(statements, owned, span);
        return Value.owned(statements, owner, span);
    }

    /// `Array.filled(n, v)` or `List.filled(n, v)`: `n` then `v` evaluated, `v` owned (retained if borrowed,
    /// which copies a pinned value once, R1), in a frame of their own; then a new storage of length `n`, held by
    /// a counted local, which traps for a negative or too large `n`; then, unless `n` is 0, `v` written at entry
    /// 0 without being moved, and copied into every entry by `fill`, which counts each collection `v` holds once
    /// per element. The frame's end releases `v` (R4).
    private Value filled(BoundExpression.FilledCollection filled) {
        var span = filled.span();
        var type = filled.type();
        var owner = frames.ownedTemp(type, span);
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var length = indexOperand(filled.length(), statements, true);
        var value = length == null ? null : evaluatedScalars(filled.value(), statements);
        if (length == null || value == null) {
            return Value.never(frames.closeStatements(frame, statements), type);
        }
        var columns = columnsOf(type.elementType());
        statements.add(new BoundStatement.Assignment(
                owner, new BoundExpression.NewStorage(columns.descriptor(), length, type, span), span));
        var storage = RuntimeCalls.read(owner, span);
        var first = RuntimeCalls.integer(0, span);
        var copies = new ArrayList<BoundStatement>();
        for (var position = 0; position < value.size(); position++) {
            copies.add(columnWrite(storage, columns, position, first, value.get(position)));
        }
        copies.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_FILL, BuiltinType.UNIT, span, storage)));
        var notEmpty = compare(BoundBinaryOperator.I32_GREATER, length, first);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(notEmpty, new BoundBlock(copies, null, true, span))), null, true, span));
        return Value.owned(frames.closeStatements(frame, statements), owner, span);
    }

    /// Evaluates `value`, the read of a capture of a scoped lambda, into `statements`, and returns its scalars,
    /// each a literal or a read of a local, a counted one borrowed: protected or checked as the call it is an
    /// operand of decided (milestone 6 design F11 rule 3); or `null` when it cannot complete normally.
    @Nullable
    List<BoundExpression> borrowedScalars(BoundExpression value, List<BoundStatement> statements) {
        var span = value.span();
        Expansion scalars;
        if (Layouts.isCompound(value.type())) {
            scalars = expansion.expand(value);
        } else {
            scalars = scalarOf(lowerer.lowerExpression(value), span);
        }
        return storedScalars(scalars, statements, span);
    }

    /// Evaluates `value`, the value of `filled` or a capture of a lambda being created, into `statements`, and
    /// returns its scalars, each a literal or a read of a local, a counted one owned; or `null` when it cannot
    /// complete normally.
    @Nullable
    List<BoundExpression> evaluatedScalars(BoundExpression value, List<BoundStatement> statements) {
        var span = value.span();
        Expansion scalars;
        if (layouts.holdsCounted(value.type())) {
            scalars = lowerer.ownership().owned(value);
        } else if (Layouts.isCompound(value.type())) {
            scalars = expansion.expand(value);
        } else {
            scalars = scalarOf(lowerer.lowerExpression(value), span);
        }
        return storedScalars(scalars, statements, span);
    }

    private static Expansion scalarOf(BoundExpression lowered, SourceSpan span) {
        return completes(lowered)
                ? Expansion.of(List.of(lowered))
                : Expansion.never(List.of(asStatement(lowered, span)));
    }

    /// Adds the prelude of `scalars` to `statements` and returns its scalars, each that is not pure stored in a
    /// hidden local first; `null` when they cannot complete normally.
    private static @Nullable List<BoundExpression> storedScalars(
            Expansion scalars, List<BoundStatement> statements, SourceSpan span) {
        statements.addAll(scalars.prelude());
        if (!scalars.completes()) {
            return null;
        }
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : scalars.scalars()) {
            reads.add(Purity.isPure(scalar) ? scalar : hidden(VALUE_NAME, scalar.type(), statements, scalar, span));
        }
        return reads;
    }

    /// Returns the value of `expression`, of a collection type, owned: a borrowed one retained (R1).
    Value owned(BoundExpression expression) {
        var value = value(expression);
        if (!value.completes() || value.source() == Protections.Source.OWNED) {
            return value;
        }
        var owner = frames.ownedTemp(expression.type(), expression.span());
        var statements = new ArrayList<>(value.prelude());
        statements.add(new BoundStatement.Assignment(owner, RuntimeCalls.retain(value.read()), expression.span()));
        return Value.owned(statements, owner, expression.span());
    }

    /// Returns the statements that store `value`, of a collection type, into the counted local `target`, which holds
    /// `null`: moved if owned, retained if borrowed (R1). `declaration` says whether the store declares `target`.
    List<BoundStatement> storeNew(LocalVariable target, BoundExpression value, boolean declaration) {
        var owned = owned(value);
        var span = value.span();
        var statements = new ArrayList<>(owned.prelude());
        if (!owned.completes()) {
            return statements;
        }
        statements.add(
                declaration
                        ? new BoundStatement.VariableDeclaration(target, owned.read(), span)
                        : new BoundStatement.Assignment(target, owned.read(), span));
        addClear(statements, owned, span);
        return statements;
    }

    /// Returns `variable = value;` for a counted `var` local: the new value stored first, then the old one released
    /// (R2).
    List<BoundStatement> assign(LocalVariable variable, BoundExpression value, SourceSpan span) {
        var owned = owned(value);
        var statements = new ArrayList<>(owned.prelude());
        if (!owned.completes()) {
            return statements;
        }
        var old = new LocalVariable(OLD_NAME, variable.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(old, RuntimeCalls.read(variable, span), span));
        statements.add(new BoundStatement.Assignment(variable, owned.read(), span));
        addClear(statements, owned, span);
        statements.add(RuntimeCalls.releaseValue(RuntimeCalls.read(old, span)));
        return statements;
    }

    /// Returns `variable = value;` for a module variable of a collection type, whose cell is a counted reference: the
    /// old value checked replaceable (design 5.4 rule 3), the new value stored, then the old one released (R2).
    List<BoundStatement> assignModuleVariable(BoundStatement.ModuleVariableAssignment assignment) {
        var span = assignment.span();
        var variable = assignment.variable();
        var owned = owned(assignment.value());
        var statements = new ArrayList<>(owned.prelude());
        if (!owned.completes()) {
            return statements;
        }
        var old = new LocalVariable(OLD_NAME, variable.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(
                old, new BoundExpression.ModuleVariableRead(variable, span), span));
        RuntimeCalls.addReplaceableCheck(statements, RuntimeCalls.read(old, span));
        statements.add(new BoundStatement.ModuleVariableAssignment(variable, owned.read(), span));
        addClear(statements, owned, span);
        statements.add(RuntimeCalls.releaseValue(RuntimeCalls.read(old, span)));
        return statements;
    }

    /// Returns `value` as the initialiser of a module variable of a collection type: an owned value, moved out of its
    /// counted local into the value the initialiser gives the cell.
    BoundExpression movedOut(BoundExpression value) {
        var owned = owned(value);
        var span = value.span();
        var statements = new ArrayList<>(owned.prelude());
        if (!owned.completes()) {
            return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), value.type());
        }
        var returned = new LocalVariable(RETURNED_NAME, value.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(returned, owned.read(), span));
        addClear(statements, owned, span);
        var read = RuntimeCalls.read(returned, span);
        return new BoundExpression.BlockValue(new BoundBlock(statements, read, true, span), value.type());
    }

    /// Returns the statements of `return value;` in a body that handles collections (design 5.4 rule 4): the value
    /// evaluated into hidden locals, an owned collection moved out of its counted local, then what the
    /// return leaves released, then the return.
    List<BoundStatement> lowerReturn(BoundStatement.Return returnStatement) {
        var span = returnStatement.span();
        var value = returnStatement.value();
        var statements = new ArrayList<BoundStatement>();
        if (value == null) {
            statements.add(new BoundStatement.ExitCleanup(null, span));
            statements.add(returnStatement);
            return statements;
        }
        var lowered = value.type() instanceof CountedType ? movedOut(value) : lowerer.lowerExpression(value);
        if (!completes(lowered)) {
            statements.add(asStatement(lowered, span));
            return statements;
        }
        var returned = lowered;
        if (!(lowered instanceof BoundExpression.Literal)) {
            var local = new LocalVariable(RETURNED_NAME, lowered.type(), LocalKind.HIDDEN, span);
            statements.add(new BoundStatement.VariableDeclaration(local, lowered, span));
            returned = RuntimeCalls.read(local, span);
        }
        statements.add(new BoundStatement.ExitCleanup(null, span));
        statements.add(new BoundStatement.Return(returned, span));
        return statements;
    }

    /// Returns the statements of a discarded value of a collection type: an owned one is released when the
    /// statement's frame ends (R4); reading a borrowed one has no effect.
    List<BoundStatement> discard(BoundExpression value) {
        return value(value).prelude();
    }

    /// Returns the statements that give `value`, of a collection type, to `result`, a counted result local that holds
    /// `null`: the value owned, then moved (design 2.6, block, `if` and `match` values).
    List<BoundStatement> assignOwned(BoundExpression value, LocalVariable result) {
        return storeNew(result, value, false);
    }

    private static void addClear(List<BoundStatement> statements, Value owned, SourceSpan span) {
        var owner = owned.owner();
        if (owner != null) {
            statements.add(RuntimeCalls.clear(owner, span));
        }
    }

    /// The value of a block of a collection type: its value alone, or its statements and value assigned to a result
    /// local.
    private Value blockValue(BoundExpression.BlockValue block) {
        var value = block.block().value();
        if (block.block().statements().isEmpty() && value != null) {
            return value(value);
        }
        return adopted(lowerer.resultLocals().expandBlock(block), block.type());
    }

    /// Returns the value of `expansion`, which a block, an `if` or a `match` of the collection type `type` gives:
    /// its result local, a counted local that the innermost frame owns ([ResultLocals#withResults]).
    private Value adopted(Expansion expansion, Type type) {
        if (!expansion.completes()) {
            return Value.never(expansion.prelude(), type);
        }
        var read = expansion.scalars().getFirst();
        if (!(read instanceof BoundExpression.LocalRead local)
                || local.variable().kind() != LocalKind.OWNED) {
            throw new IllegalStateException("the result of a value of type " + type.displayName() + " is " + read);
        }
        return Value.owned(expansion.prelude(), local.variable(), read.span());
    }

    /// The value of a field of a collection type: borrowed from the variable whose field it is, at any depth, or
    /// owned as the value it is a field of is (design 2.3).
    private Value fieldValue(BoundExpression.FieldRead read) {
        var field = expansion.expandFieldRead(read);
        if (!field.completes()) {
            return Value.never(field.prelude(), read.type());
        }
        var scalar = field.scalars().getFirst();
        var owner = CompoundOwnership.ownerOf(scalar);
        if (owner != null) {
            return Value.owned(field.prelude(), owner, read.span());
        }
        var source = Protections.isVariableRead(Protections.rootOf(read))
                ? Protections.sourceOf(read)
                : Protections.Source.STABLE;
        return new Value(field.prelude(), scalar, null, true, source, read.type());
    }

    /// The value of a call of a script function: owned, held by a counted local from its return (design 2.6, return
    /// registers).
    private Value produced(BoundExpression call) {
        var span = call.span();
        if (!completes(call)) {
            return Value.never(List.of(asStatement(call, span)), call.type());
        }
        var owner = frames.ownedTemp(call.type(), span);
        return Value.owned(List.of(new BoundStatement.Assignment(owner, call, span)), owner, span);
    }

    /// The value of any other expression of a collection type, such as a field of a compound value: retained at once,
    /// while what it was read from still covers it.
    private Value retained(BoundExpression lowered) {
        var span = lowered.span();
        if (!completes(lowered)) {
            return Value.never(List.of(asStatement(lowered, span)), lowered.type());
        }
        var owner = frames.ownedTemp(lowered.type(), span);
        var store = new BoundStatement.Assignment(owner, RuntimeCalls.retain(lowered), span);
        return Value.owned(List.of(store), owner, span);
    }

    /// `[a, b, c]`: a new storage of the literal's length, held by a counted local, then each element evaluated and
    /// written at its index, in order, in a frame of its own (design 2.6, literals).
    private Value literal(BoundExpression.ListLiteral literal) {
        var span = literal.span();
        var type = literal.type();
        var columns = columnsOf(type.elementType());
        var owner = frames.ownedTemp(type, span);
        var statements = new ArrayList<BoundStatement>();
        var length = RuntimeCalls.integer(literal.elements().size(), span);
        statements.add(new BoundStatement.Assignment(
                owner, new BoundExpression.NewStorage(columns.descriptor(), length, type, span), span));
        var storage = RuntimeCalls.read(owner, span);
        for (var index = 0; index < literal.elements().size(); index++) {
            var element = literal.elements().get(index);
            var frame = frames.open(element.span());
            var writes = writeElement(storage, RuntimeCalls.integer(index, element.span()), element, type);
            statements.addAll(frames.closeStatements(frame, writes));
            if (!Completion.endsNormally(statements)) {
                return Value.never(statements, type);
            }
        }
        return Value.owned(statements, owner, span);
    }

    /// Returns the statements that evaluate `element`, a value of the element type of `type`, and write its scalars
    /// at `index` of `storage`, a fresh entry: each owned collection it holds is moved into its column.
    List<BoundStatement> writeElement(
            BoundExpression storage, BoundExpression index, BoundExpression element, CollectionType type) {
        var elementType = type.elementType();
        var columns = columnsOf(elementType);
        var statements = new ArrayList<BoundStatement>();
        var span = element.span();
        if (elementType instanceof CountedType) {
            var owned = owned(element);
            statements.addAll(owned.prelude());
            if (owned.completes()) {
                statements.add(columnWrite(storage, columns, 0, index, owned.read()));
                addClear(statements, owned, span);
            }
            return statements;
        }
        if (Layouts.isCompound(elementType)) {
            var holdsCollection = layouts.holdsCounted(elementType);
            var scalars = holdsCollection ? lowerer.ownership().owned(element) : expansion.expand(element);
            statements.addAll(scalars.prelude());
            if (scalars.completes()) {
                for (var position = 0; position < scalars.scalars().size(); position++) {
                    statements.add(columnWrite(
                            storage, columns, position, index, scalars.scalars().get(position)));
                }
                CompoundOwnership.addClears(statements, scalars, span);
            }
            return statements;
        }
        var lowered = lowerer.lowerExpression(element);
        statements.add(
                completes(lowered) ? columnWrite(storage, columns, 0, index, lowered) : asStatement(lowered, span));
        return statements;
    }

    /// `c[i]` of a scalar type: the element's one column read at the checked index (design 5.1).
    private BoundExpression scalarRead(BoundExpression.ElementRead read) {
        var frame = frames.openOperation(List.of(read.collection(), read.index()), false, read.span());
        var statements = new ArrayList<BoundStatement>();
        var storage = storageOperand(read.collection(), statements);
        var entry = storage == null ? null : elementEntry(read, storage, statements);
        if (storage == null || entry == null) {
            return frames.close(frame, neverValue(statements, read.type(), read.span()));
        }
        var collection = (CollectionType) read.collection().type();
        var value = columnRead(
                storage, elementColumns(collection), 0, entry.index(), entry.checks(), read.type(), read.span());
        return frames.close(frame, around(statements, value, read.span()));
    }

    /// `c[i]` of a collection type: the nested collection read through its source, which covers it only for the
    /// read, so it is retained before the read's frame ends (design 2.3, reads through a temporary source).
    private Value collectionRead(BoundExpression.ElementRead read) {
        var span = read.span();
        var owner = frames.ownedTemp(read.type(), span);
        var frame = frames.openOperation(List.of(read.collection(), read.index()), false, span);
        var statements = new ArrayList<BoundStatement>();
        var storage = storageOperand(read.collection(), statements);
        var entry = storage == null ? null : elementEntry(read, storage, statements);
        if (storage != null && entry != null) {
            var columns = elementColumns((CollectionType) read.collection().type());
            var element = columnRead(storage, columns, 0, entry.index(), entry.checks(), read.type(), span);
            statements.add(new BoundStatement.Assignment(owner, RuntimeCalls.retain(element), span));
        }
        var closed = frames.closeStatements(frame, statements);
        return Completion.endsNormally(closed) ? Value.owned(closed, owner, span) : Value.never(closed, read.type());
    }

    /// Reads the scalars from `from`, inclusive, to `to`, exclusive, of the element `read` reads, of a compound
    /// type: the whole element, or a field of it, whose columns alone are read at the index, checked once (design
    /// 5.4 rule 1). Each collection among them is read through its source, which covers it only for the read, so it
    /// is retained into an owned local of the enclosing frame before the read's frame ends (design 2.3).
    Expansion readFields(BoundExpression.ElementRead read, int from, int to) {
        var span = read.span();
        var scalars = layouts.layoutOf(read.type()).scalars().subList(from, to);
        var owners = new ArrayList<@Nullable LocalVariable>();
        for (var scalar : scalars) {
            owners.add(scalar.type() instanceof CountedType ? frames.ownedTemp(scalar.type(), span) : null);
        }
        var frame = frames.openOperation(List.of(read.collection(), read.index()), false, span);
        var statements = new ArrayList<BoundStatement>();
        var storage = storageOperand(read.collection(), statements);
        var entry = storage == null ? null : elementEntry(read, storage, statements);
        if (storage == null || entry == null) {
            return frames.closeExpansion(frame, Expansion.never(statements));
        }
        var columns = elementColumns((CollectionType) read.collection().type());
        var checked = entry.checks() ? checkedIndex(storage, entry.index(), statements, span) : entry.index();
        var reads = new ArrayList<BoundExpression>();
        for (var position = 0; position < scalars.size(); position++) {
            var column = columnRead(
                    storage,
                    columns,
                    from + position,
                    checked,
                    false,
                    scalars.get(position).type(),
                    span);
            reads.add(ownedRead(owners.get(position), column, statements));
        }
        return frames.closeExpansion(frame, new Expansion(statements, reads, true));
    }

    /// Returns `column`, the read of a scalar of an element, or, when `owner` is not `null`, the read of `owner`
    /// after the statement added to `statements` that retains the collection `column` reads into it.
    private static BoundExpression ownedRead(
            @Nullable LocalVariable owner, BoundExpression column, List<BoundStatement> statements) {
        if (owner == null) {
            return column;
        }
        statements.add(new BoundStatement.Assignment(owner, RuntimeCalls.retain(column), column.span()));
        return RuntimeCalls.read(owner, column.span());
    }

    /// `c.length`.
    private BoundExpression length(BoundExpression.CollectionCall call) {
        if (call.member() != CollectionMember.LENGTH) {
            throw new IllegalStateException("not a scalar member: " + call.member());
        }
        var frame = frames.openOperation(List.of(call.receiver()), false, call.span());
        var statements = new ArrayList<BoundStatement>();
        var storage = storageOperand(call.receiver(), statements);
        if (storage == null) {
            return frames.close(frame, neverValue(statements, BuiltinType.I32, call.span()));
        }
        var length = lengthOf(storage, call.span());
        return frames.close(frame, around(statements, length, call.span()));
    }

    /// `c.get(i)`: `Some` of element `i` when `0 <= i < length`, `None` otherwise. The element's collections are
    /// read through their source, which covers them only for the read, so they are retained into owned locals of
    /// the enclosing frame (design 2.3).
    private Expansion get(BoundExpression.CollectionCall call) {
        var span = call.span();
        var receiver = call.receiver();
        var index = call.arguments().getFirst();
        var option = (OptionType) call.type();
        var owners = new ArrayList<@Nullable LocalVariable>();
        for (var scalar : layouts.layoutOf(option).scalars()) {
            owners.add(scalar.type() instanceof CountedType ? frames.ownedTemp(scalar.type(), span) : null);
        }
        var frame = frames.openOperation(List.of(receiver, index), false, span);
        var statements = new ArrayList<BoundStatement>();
        var storage = storageOperand(receiver, statements);
        var position = storage == null ? null : indexOperand(index, statements, true);
        if (storage == null || position == null) {
            return frames.closeExpansion(frame, Expansion.never(statements));
        }
        var length = hidden(LENGTH_NAME, BuiltinType.I32, statements, lengthOf(storage, span), span);
        var inRange = new BoundExpression.Binary(
                BoundBinaryOperator.BOOL_EAGER_AND,
                compare(BoundBinaryOperator.I32_GREATER_OR_EQUAL, position, RuntimeCalls.integer(0, span)),
                compare(BoundBinaryOperator.I32_LESS, position, length),
                BuiltinType.BOOL,
                span,
                span);
        var results = optionResults(option, statements, span);
        var some = someOf(option, results, owners, storage, columnsOf(option.valueType()), position, span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(inRange, new BoundBlock(some, null, true, span))), null, true, span));
        return frames.closeExpansion(frame, new Expansion(statements, readsOf(results, owners, span), true));
    }

    /// Returns the result locals of a value of type `option`, declared in `statements`: its tag `None`, every other
    /// scalar neutral. They are hidden locals, never counted: an owned collection goes into an owned local.
    List<LocalVariable> optionResults(OptionType option, List<BoundStatement> statements, SourceSpan span) {
        var results = new ArrayList<LocalVariable>();
        var scalars = layouts.layoutOf(option).scalars();
        for (var index = 0; index < scalars.size(); index++) {
            var result = new LocalVariable(RESULT_NAME, scalars.get(index).type(), LocalKind.HIDDEN, span);
            results.add(result);
            var initial = index == 0
                    ? RuntimeCalls.integer(BuiltinVariants.NONE_TAG, span)
                    : ResultLocals.neutralValueOf(result.type(), span);
            statements.add(new BoundStatement.VariableDeclaration(result, initial, span));
        }
        return results;
    }

    /// Returns the statements that make `results`, the result locals of a value of type `option`, `Some` of element
    /// `index`, checked already, of `storage`, whose columns `columns` are (a map value's follow its key's); a
    /// scalar whose slot has an owner in `owners` is retained into it instead.
    List<BoundStatement> someOf(
            OptionType option,
            List<LocalVariable> results,
            List<@Nullable LocalVariable> owners,
            BoundExpression storage,
            ColumnLayout columns,
            BoundExpression index,
            SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        statements.add(new BoundStatement.Assignment(
                results.getFirst(), RuntimeCalls.integer(BuiltinVariants.SOME_TAG, span), span));
        var scalars = layouts.layoutOf(option.valueType()).scalars();
        var slots = layouts.fieldSlots(option, BuiltinVariants.SOME_TAG, 0);
        for (var position = 0; position < scalars.size(); position++) {
            var read = columnRead(
                    storage,
                    columns,
                    position,
                    index,
                    false,
                    scalars.get(position).type(),
                    span);
            var slot = slots.get(position);
            var owner = owners.get(slot);
            statements.add(
                    owner == null
                            ? new BoundStatement.Assignment(results.get(slot), read, span)
                            : new BoundStatement.Assignment(owner, RuntimeCalls.retain(read), span));
        }
        return statements;
    }

    /// Lowers `collection`, the receiver of a read, into `statements`, and returns the expression of its storage, a
    /// read of a local or the empty storage, or `null` when its evaluation cannot complete normally.
    @Nullable
    BoundExpression storageOperand(BoundExpression collection, List<BoundStatement> statements) {
        var lowered = lower(collection);
        if (!completes(lowered)) {
            statements.add(asStatement(lowered, collection.span()));
            return null;
        }
        if (lowered instanceof BoundExpression.LocalRead || lowered instanceof BoundExpression.EmptyStorage) {
            return lowered;
        }
        return hidden(STORAGE_NAME, collection.type(), statements, lowered, collection.span());
    }

    /// Lowers `index` into `statements` and returns the expression of its value, evaluated once: a literal or a read
    /// of a local that nothing assigns later, else a hidden local (always when `capture`, unless a literal); or
    /// `null` when its evaluation cannot complete normally.
    @Nullable
    BoundExpression indexOperand(BoundExpression index, List<BoundStatement> statements, boolean capture) {
        var lowered = lowerer.lowerExpression(index);
        if (!completes(lowered)) {
            statements.add(asStatement(lowered, index.span()));
            return null;
        }
        var keep = lowered instanceof BoundExpression.Literal || (!capture && Purity.isPure(lowered));
        return keep ? lowered : hidden(INDEX_NAME, BuiltinType.I32, statements, lowered, index.span());
    }

    /// Returns `index` checked against the length of `storage`, stored in a hidden local declared in `statements`.
    BoundExpression checkedIndex(
            BoundExpression storage, BoundExpression index, List<BoundStatement> statements, SourceSpan span) {
        var checked =
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_CHECK_INDEX, BuiltinType.I32, span, storage, index);
        return hidden(INDEX_NAME, BuiltinType.I32, statements, checked, span);
    }

    /// Returns the read of a hidden local declared in `statements` that holds `value`.
    static BoundExpression hidden(
            String name, Type type, List<BoundStatement> statements, BoundExpression value, SourceSpan span) {
        var local = new LocalVariable(name, type, LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(local, value, span));
        return RuntimeCalls.read(local, span);
    }

    /// Returns the read of column `position` of the element at `index` of `storage`, of the scalar type `type`.
    static BoundExpression columnRead(
            BoundExpression storage,
            ColumnLayout columns,
            int position,
            BoundExpression index,
            boolean checksIndex,
            Type type,
            SourceSpan span) {
        var column = columns.columns().get(position);
        var access = new BoundExpression.ColumnAccess(column.kind(), column.number());
        return new BoundExpression.ColumnRead(storage, access, index, checksIndex, type, span);
    }

    /// Returns the write of `value` into column `position` of the element at `index`, checked, of `storage`.
    static BoundStatement columnWrite(
            BoundExpression storage, ColumnLayout columns, int position, BoundExpression index, BoundExpression value) {
        var column = columns.columns().get(position);
        var access = new BoundExpression.ColumnAccess(column.kind(), column.number());
        return new BoundStatement.ColumnWrite(storage, access, index, value, value.span());
    }

    /// Returns `storage.length()`.
    static BoundExpression lengthOf(BoundExpression storage, SourceSpan span) {
        return RuntimeCalls.onStorage(CompilerRuntime.COLUMN_STORAGE_LENGTH, BuiltinType.I32, span, storage);
    }

    /// Returns the columns of a collection of `elementType`.
    ColumnLayout columnsOf(Type elementType) {
        return ColumnLayout.of(elementType, layouts);
    }

    /// Returns the columns of the storage of a collection of type `type`: its elements', or a map's entries'.
    ColumnLayout storageColumns(CollectionType type) {
        return type instanceof MapType map ? ColumnLayout.ofMap(map, layouts) : columnsOf(type.elementType());
    }

    /// Returns the columns of the elements of a collection of type `type`, numbered as in its storage: a map's values
    /// come after its keys.
    ColumnLayout elementColumns(CollectionType type) {
        return type instanceof MapType map
                ? ColumnLayout.ofMap(map, layouts).valueLayout()
                : columnsOf(type.elementType());
    }

    /// Evaluates the index or key of `read` into `statements`, after its collection, whose storage `storage` reads,
    /// and returns the element it names: an index still to check against the length, or the entry of a present key
    /// (`key not found` otherwise); `null` when the evaluation cannot complete normally.
    private @Nullable Entry elementEntry(
            BoundExpression.ElementRead read, BoundExpression storage, List<BoundStatement> statements) {
        if (read.collection().type() instanceof MapType map) {
            var key = maps.keyOperand(read.index(), statements);
            return key == null ? null : new Entry(maps.foundEntry(storage, map, key, statements, read.span()), false);
        }
        var index = indexOperand(read.index(), statements, false);
        return index == null ? null : new Entry(index, true);
    }

    /// Returns the immortal empty storage of the element layout of `empty`'s type.
    BoundExpression emptyStorage(BoundExpression.EmptyCollection empty) {
        var type = empty.type();
        return new BoundExpression.EmptyStorage(storageColumns(type).descriptor(), type, empty.span());
    }

    private static BoundExpression compare(BoundBinaryOperator operator, BoundExpression left, BoundExpression right) {
        return new BoundExpression.Binary(operator, left, right, BuiltinType.BOOL, left.span(), left.span());
    }

    /// Returns the reads of `results`, each replaced by the read of its owner in `owners`, if it has one.
    static List<BoundExpression> readsOf(
            List<LocalVariable> results, List<@Nullable LocalVariable> owners, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var index = 0; index < results.size(); index++) {
            var owner = owners.get(index);
            reads.add(RuntimeCalls.read(owner == null ? results.get(index) : owner, span));
        }
        return reads;
    }

    static List<BoundExpression> readsOf(List<LocalVariable> locals, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var local : locals) {
            reads.add(RuntimeCalls.read(local, span));
        }
        return reads;
    }

    private static BoundExpression around(List<BoundStatement> statements, BoundExpression value, SourceSpan span) {
        if (statements.isEmpty()) {
            return value;
        }
        return new BoundExpression.BlockValue(new BoundBlock(statements, value, true, span), value.type());
    }

    private static BoundExpression neverValue(List<BoundStatement> statements, Type type, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), type);
    }

    /// Walks a bound tree and records whether it holds an expression this class lowers, or a value holding a
    /// collection.
    private static final class CollectionFinder {

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);
        private final Layouts layouts;
        private boolean found;

        CollectionFinder(Layouts layouts) {
            this.layouts = layouts;
        }

        private void visit(BoundStatement statement) {
            found |= statement instanceof BoundStatement.ElementStore;
        }

        private void visit(BoundExpression expression) {
            found |= handles(expression) || layouts.holdsCounted(expression.type());
        }
    }

    /// The element an index or a key names.
    ///
    /// @param index the index or entry, a literal or a read of a local
    /// @param checks whether it is an index still to check against the length
    private record Entry(BoundExpression index, boolean checks) {}

    /// A value of a collection type, lowered.
    ///
    /// @param prelude the statements that compute it; when it cannot complete normally, they end with the one that
    ///     cannot
    /// @param read the expression that reads it after the prelude: a read of a local, of a module variable, of the
    ///     element a `for var` alias is, or the empty storage
    /// @param owner the counted local that holds it, for an owned value
    /// @param completes whether its evaluation completes normally
    /// @param source where it comes from
    /// @param type its type
    record Value(
            List<BoundStatement> prelude,
            BoundExpression read,
            @Nullable LocalVariable owner,
            boolean completes,
            Protections.Source source,
            Type type) {

        Value {
            prelude = List.copyOf(prelude);
        }

        static Value borrowed(BoundExpression read, Protections.Source source) {
            return new Value(List.of(), read, null, true, source, read.type());
        }

        static Value owned(List<BoundStatement> prelude, LocalVariable owner, SourceSpan span) {
            return new Value(
                    prelude, RuntimeCalls.read(owner, span), owner, true, Protections.Source.OWNED, owner.type());
        }

        static Value never(List<BoundStatement> prelude, Type type) {
            var span = prelude.getLast().span();
            var read = new BoundExpression.NullLiteral(span);
            return new Value(prelude, read, null, false, Protections.Source.OWNED, type);
        }

        /// Returns the value as one expression: its prelude, then its read, in a value block.
        BoundExpression expression(SourceSpan span) {
            if (!completes) {
                return new BoundExpression.BlockValue(new BoundBlock(prelude, null, false, span), type);
            }
            if (prelude.isEmpty()) {
                return read;
            }
            return new BoundExpression.BlockValue(new BoundBlock(prelude, read, true, span), read.type());
        }
    }
}
