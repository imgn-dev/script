package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.LambdaForms;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The operation frames of the ownership pass (milestone 5 design 2.3, 5.4 rules 1, 2 and 4): each statement, each
/// loop condition and each operation that holds collection operands opens one, and its end releases the owned values
/// it produced (R4) and undoes the protections it made (R3).
///
/// An owned value lives in a counted hidden local (an `OWNED` local, a slot of the method's pool) from its production
/// until a store moves it, setting the local to `null`, or its frame ends and releases it. A frame that protects an
/// operand records the pin stack's depth when it starts, in a `PIN_DEPTH` local, and unwinds to it when it ends; a
/// jump out of it unwinds to it too ([BoundStatement.ExitCleanup]).
///
/// The operation that lowers operands decides which ones to protect, before lowering them, from their bound
/// form ([Protections]); the lowering of each collection operand then takes that decision ([#takeProtection]).
/// With the borrow checker, every borrowed operand of an operation records its storage's version at its read
/// and checks it when the frame ends, once the operation is done (plan refinement 6); a protected scrutinee,
/// when an arm is chosen.
final class OwnershipFrames {

    private static final String OWNED_NAME = "owned";

    private static final String DEPTH_NAME = "depth";

    private static final String HELD_NAME = "held";

    private static final String VERSION_NAME = "version";

    private static final String RESULT_NAME = "result";

    private static final String LIVE_NAME = "live";

    private final Deque<Frame> frames = new ArrayDeque<>();

    /// The operands to protect at their read, decided by the operation that holds them. Only looked up, never iterated.
    private final Set<BoundExpression> protectedOperands = Collections.newSetFromMap(new IdentityHashMap<>());

    /// The operands whose version the borrow checker checks when their frame ends. Only looked up, never iterated.
    private final Set<BoundExpression> checkedOperands = Collections.newSetFromMap(new IdentityHashMap<>());

    private final boolean borrowChecks;
    private final SourceText source;
    private final Layouts layouts;

    OwnershipFrames(boolean borrowChecks, SourceText source, Layouts layouts) {
        this.borrowChecks = borrowChecks;
        this.source = source;
        this.layouts = layouts;
    }

    /// Returns whether the code calls the borrow checker.
    boolean borrowChecks() {
        return borrowChecks;
    }

    /// Opens a frame for code written at `span`, with no operand to protect.
    Frame open(SourceSpan span) {
        var frame = new Frame(span);
        frames.push(frame);
        return frame;
    }

    /// Opens the frame of an operation on `boundOperands`, in evaluation order, and marks those to protect at
    /// their read: an operation that `runsScriptCode` (a call) may change any place that is not a local. The
    /// captures of a scoped lambda are operands of its call at its position (milestone 6 design F11 rule 3).
    Frame openOperation(List<BoundExpression> boundOperands, boolean runsScriptCode, SourceSpan span) {
        var frame = open(span);
        var operands = LambdaForms.withScopedCaptures(boundOperands);
        for (var index = 0; index < operands.size(); index++) {
            var operand = operands.get(index);
            if (!layouts.holdsCounted(operand.type())) {
                continue;
            }
            if (Protections.needsProtection(operands, index, runsScriptCode)) {
                protectedOperands.add(operand);
            }
            if (borrowChecks && Protections.isBorrowed(operand)) {
                checkedOperands.add(operand);
            }
        }
        return frame;
    }

    /// Makes the innermost frame unwind the pin stack when it ends: an entry pushed for a scoped value, which
    /// the operation framed takes (milestone 6 design F11 rule 2).
    void unwindAtEnd() {
        recordDepth(innermost());
    }

    /// Marks `operand` to be protected at its read, whatever follows it, and, with the borrow checker, to have
    /// its version checked when its protection ends.
    void markProtected(BoundExpression operand) {
        protectedOperands.add(operand);
        if (borrowChecks) {
            checkedOperands.add(operand);
        }
    }

    /// Moves to `value` what was decided for `operand`, a block holding only `value`: its protection and its
    /// check.
    void moveMarks(BoundExpression operand, BoundExpression value) {
        if (protectedOperands.remove(operand)) {
            protectedOperands.add(value);
        }
        if (checkedOperands.remove(operand)) {
            checkedOperands.add(value);
        }
    }

    /// Returns and forgets whether `operand` is to be protected at its read.
    boolean takeProtection(BoundExpression operand) {
        return protectedOperands.remove(operand);
    }

    /// Returns and forgets whether `operand`'s version is to be checked when its frame ends.
    boolean takeCheck(BoundExpression operand) {
        return checkedOperands.remove(operand);
    }

    /// Returns a new counted hidden local of the collection type `type`, which the innermost frame releases when it
    /// ends unless a store moved its value out.
    LocalVariable ownedTemp(Type type, SourceSpan span) {
        var owned = new LocalVariable(OWNED_NAME, type, LocalKind.OWNED, span);
        adopt(owned);
        return owned;
    }

    /// Makes the innermost frame release `owned`, an owned local made elsewhere, when it ends.
    void adopt(LocalVariable owned) {
        innermost().temps.add(owned);
    }

    /// Adds to `statements` the capture of `value`, a borrowed storage read from a place: its read into a hidden
    /// local, protected when `protect`, its version recorded for the frame's end when `check`; returns that local.
    LocalVariable capture(
            BoundExpression value, boolean protect, boolean check, List<BoundStatement> statements, SourceSpan span) {
        var captured = protect ? protect(value, span) : check(value, span);
        statements.addAll(captured.statements());
        if (protect && check) {
            addVersionCheck(statements, captured.local(), span);
        }
        return captured.local();
    }

    /// Takes from `frame`, the innermost, the owned values it holds so far, which a `match` or an `if let` whose
    /// scrutinee they are releases itself once an arm is chosen or its match fails (design 2.6), and returns what
    /// that choice runs.
    Choice takeChoice(Frame frame) {
        if (innermost() != frame) {
            throw new IllegalStateException("a choice taken from a frame that is not the innermost");
        }
        var owned = List.copyOf(frame.temps);
        frame.temps.clear();
        var checks = List.copyOf(frame.checks);
        frame.checks.clear();
        return new Choice(owned, frame.depth, checks, frame.span);
    }

    /// Returns the pin of `storage`, a collection on the path of a `for var` loop (design 3.2), which the innermost
    /// frame, the loop's, undoes when it ends.
    BoundStatement pin(BoundExpression storage) {
        recordDepth(innermost());
        return RuntimeCalls.pin(storage);
    }

    /// Adds to `statements` the capture of `value`, the borrowed storage of a loop without `var` that may be live
    /// (design 3.1 rule 4, 5.2): its read into a hidden local, then the identity test against `pinned`, the
    /// storages the enclosing `for var` loops pinned. When the storage is one of them, the loop is live and takes
    /// nothing; otherwise it is protected when `protect`. With the borrow checker, its version is recorded and
    /// checked when the frame ends, a live loop's as [BorrowChecks#LIVE_VERSION], since the enclosing alias writes
    /// change it.
    /// Returns the local holding the storage and the one holding whether the loop is live.
    LiveCapture captureLive(
            BoundExpression value,
            boolean protect,
            List<LocalVariable> pinned,
            List<BoundStatement> statements,
            SourceSpan span) {
        var frame = innermost();
        var held = hoisted(frame, HELD_NAME, value.type(), span);
        statements.add(new BoundStatement.Assignment(held, value, span));
        var heldRead = RuntimeCalls.read(held, span);
        var live = liveTest(held, pinned, statements, span);
        var liveRead = RuntimeCalls.read(live, span);
        if (protect) {
            recordDepth(frame);
            var notLive =
                    new BoundExpression.Unary(BoundUnaryOperator.BOOL_NOT, liveRead, BuiltinType.BOOL, span, span);
            statements.add(ifThen(notLive, RuntimeCalls.protect(heldRead), span));
        }
        if (borrowChecks) {
            var version = addVersionCheck(statements, held, span);
            var sentinel = RuntimeCalls.integer(BorrowChecks.LIVE_VERSION, span);
            statements.add(ifThen(liveRead, new BoundStatement.Assignment(version, sentinel, span), span));
        }
        return new LiveCapture(held, live);
    }

    /// Adds to `statements` the capture of `value`, the read of an element of a collection that a loop nested in a
    /// `for var` iterates (design 5.2): its read into a hidden local, then the identity test against `pinned`. When
    /// the loop is live, it takes nothing; otherwise the element is retained into an owned local of the innermost
    /// frame, which the hidden local then reads: a copy if a caller's `for var` pins it (R1). Returns the local
    /// holding the storage and the one holding whether the loop is live.
    LiveCapture captureElement(
            BoundExpression value, List<LocalVariable> pinned, List<BoundStatement> statements, SourceSpan span) {
        var frame = innermost();
        var held = hoisted(frame, HELD_NAME, value.type(), span);
        statements.add(new BoundStatement.Assignment(held, value, span));
        var live = liveTest(held, pinned, statements, span);
        var owned = ownedTemp(value.type(), span);
        var retain = new BoundStatement.Assignment(owned, RuntimeCalls.retain(RuntimeCalls.read(held, span)), span);
        var reread = new BoundStatement.Assignment(held, RuntimeCalls.read(owned, span), span);
        var notLive = new BoundExpression.Unary(
                BoundUnaryOperator.BOOL_NOT, RuntimeCalls.read(live, span), BuiltinType.BOOL, span, span);
        var block = new BoundBlock(List.of(retain, reread), null, true, span);
        statements.add(new BoundStatement.If(List.of(new BoundIfArm(notLive, block)), null, true, span));
        return new LiveCapture(held, live);
    }

    /// Adds to `statements` the declaration of a `bool` hidden local holding whether the storage `held` holds is one
    /// of `pinned`, and returns it.
    private static LocalVariable liveTest(
            LocalVariable held, List<LocalVariable> pinned, List<BoundStatement> statements, SourceSpan span) {
        BoundExpression identical = null;
        for (var storage : pinned) {
            var test = new BoundExpression.Binary(
                    BoundBinaryOperator.REFERENCE_EQUAL,
                    RuntimeCalls.read(held, span),
                    RuntimeCalls.read(storage, span),
                    BuiltinType.BOOL,
                    span,
                    span);
            identical = identical == null
                    ? test
                    : new BoundExpression.Binary(
                            BoundBinaryOperator.BOOL_OR, identical, test, BuiltinType.BOOL, span, span);
        }
        var live = new LocalVariable(LIVE_NAME, BuiltinType.BOOL, LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(
                live, identical == null ? new BoundExpression.BooleanLiteral(false, span) : identical, span));
        return live;
    }

    private static BoundStatement ifThen(BoundExpression condition, BoundStatement statement, SourceSpan span) {
        var block = new BoundBlock(List.of(statement), null, true, span);
        return new BoundStatement.If(List.of(new BoundIfArm(condition, block)), null, true, span);
    }

    private static void recordDepth(Frame frame) {
        if (frame.depth == null) {
            frame.depth = new LocalVariable(DEPTH_NAME, BuiltinType.I32, LocalKind.PIN_DEPTH, frame.span);
        }
    }

    /// Returns the statements that read `value`, a borrowed storage, into a hidden local and protect it, the
    /// protection undone when the innermost frame ends; and the read of that local.
    Captured protect(BoundExpression value, SourceSpan span) {
        var frame = innermost();
        recordDepth(frame);
        var held = hoisted(frame, HELD_NAME, value.type(), span);
        var statements = new ArrayList<BoundStatement>();
        statements.add(new BoundStatement.Assignment(held, value, span));
        statements.add(RuntimeCalls.protect(RuntimeCalls.read(held, span)));
        return new Captured(statements, held);
    }

    /// Returns the statements that read `value`, a borrowed storage, into a hidden local, record its version, and
    /// make the innermost frame check it when it ends; and the read of that local.
    Captured check(BoundExpression value, SourceSpan span) {
        var held = hoisted(innermost(), HELD_NAME, value.type(), span);
        var statements = new ArrayList<BoundStatement>();
        statements.add(new BoundStatement.Assignment(held, value, span));
        addVersionCheck(statements, held, span);
        return new Captured(statements, held);
    }

    /// Adds to `statements` the record of the version of the storage `held` holds, read at `span`, and makes the
    /// innermost frame check it when it ends; returns the local holding the version.
    LocalVariable addVersionCheck(List<BoundStatement> statements, LocalVariable held, SourceSpan span) {
        var frame = innermost();
        var version = hoisted(frame, VERSION_NAME, BuiltinType.I32, span);
        var read = RuntimeCalls.read(held, span);
        statements.add(new BoundStatement.Assignment(
                version,
                RuntimeCalls.onStorage(CompilerRuntime.BORROW_CHECKS_READ, BuiltinType.I32, span, read),
                span));
        frame.checks.add(new VersionCheck(held, version, span));
        return version;
    }

    /// Returns the borrow checker's check of `check` at the last use, on the line of `useSpan`, of what it
    /// read.
    private BoundStatement checkStatement(VersionCheck check, SourceSpan useSpan) {
        var span = check.readSpan();
        return RuntimeCalls.statement(RuntimeCalls.call(
                RuntimeCalls.storageMember(
                        CompilerRuntime.BORROW_CHECKS_CHECK, check.held().type()),
                BuiltinType.UNIT,
                useSpan,
                RuntimeCalls.read(check.held(), span),
                RuntimeCalls.read(check.version(), span),
                RuntimeCalls.integer(lineOf(span), span),
                RuntimeCalls.integer(lineOf(useSpan), useSpan)));
    }

    /// Returns the borrow checker's check, at its last use on the line of `span`, that the storage `value` holds is
    /// still held, or `null` without the borrow checker.
    @Nullable
    BoundStatement held(BoundExpression value, SourceSpan span) {
        if (!borrowChecks) {
            return null;
        }
        return RuntimeCalls.statement(RuntimeCalls.call(
                RuntimeCalls.storageMember(CompilerRuntime.BORROW_CHECKS_HELD, value.type()),
                BuiltinType.UNIT,
                span,
                value,
                RuntimeCalls.integer(lineOf(span), span)));
    }

    /// Returns the borrow checker's record that the storage `value` holds was changed in place, or `null` without
    /// it.
    @Nullable
    BoundStatement changed(BoundExpression value) {
        if (!borrowChecks) {
            return null;
        }
        return RuntimeCalls.statement(
                RuntimeCalls.onStorage(CompilerRuntime.BORROW_CHECKS_CHANGED, BuiltinType.UNIT, value.span(), value));
    }

    /// Returns the release of `owned` at the end of its use on the line of `span`, after the borrow checker's check
    /// that it is still held.
    List<BoundStatement> releaseOf(LocalVariable owned, SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        addIfPresent(statements, held(RuntimeCalls.read(owned, span), span));
        statements.add(RuntimeCalls.release(owned, span));
        return statements;
    }

    /// Ends `frame`, the innermost, around `value`, the operation it framed: the value is computed, then the frame's
    /// checks, releases and unwinding run, then the value is read.
    BoundExpression close(Frame frame, BoundExpression value) {
        pop(frame);
        if (frame.isEmpty()) {
            return value;
        }
        var span = value.span();
        var statements = new ArrayList<BoundStatement>();
        addDepth(statements, frame);
        if (!Completion.completes(value)) {
            statements.add(Completion.asStatement(value, span));
            return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), value.type());
        }
        BoundExpression result = null;
        if (value.type() == BuiltinType.UNIT) {
            statements.add(RuntimeCalls.statement(value));
        } else {
            var local = new LocalVariable(RESULT_NAME, value.type(), LocalKind.HIDDEN, span);
            statements.add(new BoundStatement.VariableDeclaration(local, value, span));
            result = RuntimeCalls.read(local, span);
        }
        statements.addAll(end(frame));
        return new BoundExpression.BlockValue(new BoundBlock(statements, result, true, span), value.type());
    }

    /// Ends `frame`, the innermost, around `body`, the statements it framed.
    List<BoundStatement> closeStatements(Frame frame, List<BoundStatement> body) {
        pop(frame);
        if (frame.isEmpty()) {
            return body;
        }
        var statements = new ArrayList<BoundStatement>();
        addDepth(statements, frame);
        statements.addAll(body);
        if (Completion.endsNormally(body)) {
            statements.addAll(end(frame));
        }
        return statements;
    }

    /// Ends `frame`, the innermost, around `value`, a value taken apart: its scalars are stored in hidden locals,
    /// unless they are literals or reads of locals, before the frame's end runs. An owned value of the frame that a
    /// scalar reads is the value's, not a consumed operand's: the enclosing frame releases it instead.
    Expansion closeExpansion(Frame frame, Expansion value) {
        pop(frame);
        passOutward(frame, value.scalars());
        if (frame.isEmpty()) {
            return value;
        }
        var statements = new ArrayList<BoundStatement>();
        addDepth(statements, frame);
        statements.addAll(value.prelude());
        if (!value.completes()) {
            return Expansion.never(statements);
        }
        var scalars = new ArrayList<BoundExpression>();
        for (var scalar : value.scalars()) {
            if (Purity.isLocalReadOrLiteral(scalar)) {
                scalars.add(scalar);
            } else {
                var local = new LocalVariable(RESULT_NAME, scalar.type(), LocalKind.HIDDEN, scalar.span());
                statements.add(new BoundStatement.VariableDeclaration(local, scalar, scalar.span()));
                scalars.add(RuntimeCalls.read(local, scalar.span()));
            }
        }
        statements.addAll(end(frame));
        return new Expansion(statements, scalars, true);
    }

    /// Returns the statements that `choice` runs: the borrow checks of the scrutinee, whose last use the
    /// bindings were, the release of each owned value of the scrutinee, then the unwinding of its protections.
    List<BoundStatement> choiceStatements(Choice choice, SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        for (var check : choice.checks()) {
            statements.add(checkStatement(check, choice.span()));
        }
        for (var owned : choice.owned()) {
            statements.addAll(releaseOf(owned, span));
        }
        var depth = choice.depth();
        if (depth != null) {
            statements.add(RuntimeCalls.unwindTo(depth, span));
        }
        return statements;
    }

    /// Returns the line of `span`, as the borrow checker reports it.
    int lineOf(SourceSpan span) {
        return source.lineOf(span.start());
    }

    private Frame innermost() {
        var frame = frames.peek();
        if (frame == null) {
            throw new IllegalStateException("an owned value outside every frame");
        }
        return frame;
    }

    /// Moves the owned values of `frame`, which has just ended, that `scalars` read to the frame that encloses it.
    private void passOutward(Frame frame, List<BoundExpression> scalars) {
        for (var scalar : scalars) {
            if (scalar instanceof BoundExpression.LocalRead read && frame.temps.remove(read.variable())) {
                innermost().temps.add(read.variable());
            }
        }
    }

    private void pop(Frame frame) {
        if (frames.pop() != frame) {
            throw new IllegalStateException("frames closed out of order");
        }
    }

    /// Adds the declarations that start `frame`: its pin depth, and the locals its end reads, which the operands
    /// it frames assign in blocks of their own.
    private static void addDepth(List<BoundStatement> statements, Frame frame) {
        var depth = frame.depth;
        if (depth != null) {
            statements.add(new BoundStatement.VariableDeclaration(depth, RuntimeCalls.depth(frame.span), frame.span));
        }
        for (var local : frame.hoisted) {
            var initial = local.type() == BuiltinType.I32
                    ? RuntimeCalls.integer(0, frame.span)
                    : new BoundExpression.NullLiteral(frame.span);
            statements.add(new BoundStatement.VariableDeclaration(local, initial, frame.span));
        }
    }

    /// Returns a new hidden local of `frame`, declared when it starts, so that its end can read it.
    private static LocalVariable hoisted(Frame frame, String name, Type type, SourceSpan span) {
        var local = new LocalVariable(name, type, LocalKind.HIDDEN, span);
        frame.hoisted.add(local);
        return local;
    }

    /// Returns what ends `frame`: its borrow checks, the releases of its owned values, last made first, and the
    /// unwinding of its protections.
    private List<BoundStatement> end(Frame frame) {
        var statements = new ArrayList<BoundStatement>();
        for (var check : frame.checks) {
            statements.add(checkStatement(check, frame.span));
        }
        for (var index = frame.temps.size() - 1; index >= 0; index--) {
            statements.addAll(releaseOf(frame.temps.get(index), frame.span));
        }
        var depth = frame.depth;
        if (depth != null) {
            statements.add(RuntimeCalls.unwindTo(depth, frame.span));
        }
        return statements;
    }

    private static void addIfPresent(List<BoundStatement> statements, @Nullable BoundStatement statement) {
        if (statement != null) {
            statements.add(statement);
        }
    }

    /// A value read into a hidden local by `statements`, and the read of that local.
    record Captured(List<BoundStatement> statements, LocalVariable local) {

        Captured {
            statements = List.copyOf(statements);
        }

        /// Returns the value of the read, after the statements.
        BoundExpression value(SourceSpan span) {
            var read = RuntimeCalls.read(local, span);
            return new BoundExpression.BlockValue(new BoundBlock(statements, read, true, span), local.type());
        }
    }

    /// The capture of the storage of a loop that may be live: the local holding it, and the `bool` local holding
    /// whether the loop is live.
    record LiveCapture(LocalVariable held, LocalVariable live) {}

    /// What a `match` or an `if let` written at `span` runs once an arm is chosen or its match fails
    /// (design 2.6): the borrow checks of its scrutinee, the release of the owned values its scrutinee holds,
    /// and the unwinding to `depth` of its protections, if any.
    record Choice(
            List<LocalVariable> owned, @Nullable LocalVariable depth, List<VersionCheck> checks, SourceSpan span) {

        Choice {
            owned = List.copyOf(owned);
            checks = List.copyOf(checks);
        }
    }

    /// A version the borrow checker recorded, at `readSpan`, in `version` for the storage `held` holds.
    record VersionCheck(LocalVariable held, LocalVariable version, SourceSpan readSpan) {}

    /// One frame: the owned values it releases, the depth it unwinds to, the borrow checks it makes.
    static final class Frame {

        private final SourceSpan span;
        private final List<LocalVariable> temps = new ArrayList<>();
        private final List<VersionCheck> checks = new ArrayList<>();
        private final List<LocalVariable> hoisted = new ArrayList<>();
        private @Nullable LocalVariable depth;

        private Frame(SourceSpan span) {
            this.span = span;
        }

        private boolean isEmpty() {
            return temps.isEmpty() && checks.isEmpty() && hoisted.isEmpty() && depth == null;
        }
    }
}
