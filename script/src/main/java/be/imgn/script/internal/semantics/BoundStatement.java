package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A statement of the bound tree.
///
/// Each statement knows whether it completes normally (design 4): whether running it can reach the next statement.
/// The code generator relies on it to emit no jump that could never run and no label that nothing reaches.
///
/// The nodes are grouped in families ([Discarding], [Store], [ModuleVariableStore], [GlobalVariableStore],
/// [JavaFieldStore], [Lowered], [Branching], [Looping], [Jump]) so that a stage can dispatch on a handful of cases.
public sealed interface BoundStatement {

    SourceSpan span();

    boolean completesNormally();

    /// A statement that stores a value in a local variable.
    sealed interface Store extends BoundStatement {

        LocalVariable variable();

        /// The value stored; the statement completes normally when it does.
        BoundExpression value();

        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value());
        }
    }

    /// A statement that stores a value in the cell of a module variable.
    sealed interface ModuleVariableStore extends BoundStatement {

        ModuleVariableSymbol variable();

        /// The value stored; the statement completes normally when it does.
        BoundExpression value();

        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value());
        }
    }

    /// A statement that stores a value in the cell of a global variable (design 3.2).
    sealed interface GlobalVariableStore extends BoundStatement {

        /// The variable's path.
        String path();

        /// The variable's signature when the module was compiled.
        VariableSignature signature();

        /// The value stored; the statement completes normally when it does.
        BoundExpression value();

        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value());
        }
    }

    /// A statement that stores a value in a field of a Java object, or in a static field of a declared Java class
    /// (milestone 3 design 4.1).
    sealed interface JavaFieldStore extends BoundStatement {

        /// The field, writable by scripts.
        JavaField field();

        /// The object whose field is stored, evaluated before the value, or `null` for a static field.
        @Nullable
        BoundExpression receiver();

        /// The value stored.
        BoundExpression value();

        /// The statement completes normally when its receiver and its value do.
        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.allCompleteNormally(Operands.of(this));
        }
    }

    /// A loop.
    sealed interface Looping extends BoundStatement {

        LoopTarget target();
    }

    /// A statement that only lowering creates, for the code generator (milestone 4 design 7.5); the binder never does.
    sealed interface Lowered extends BoundStatement {}

    /// A statement that runs one of several blocks: an `if` or a `match`.
    sealed interface Branching extends BoundStatement {}

    /// A statement that jumps: it never completes normally.
    sealed interface Jump extends BoundStatement {

        @Override
        default boolean completesNormally() {
            return false;
        }
    }

    /// A statement that evaluates an expression and discards its value: an expression statement or `let _`.
    sealed interface Discarding extends BoundStatement {

        /// Returns the expression whose value is discarded.
        BoundExpression value();

        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value());
        }
    }

    /// An expression whose value, if any, is discarded.
    record ExpressionStatement(BoundExpression expression, SourceSpan span) implements Discarding {

        @Override
        public BoundExpression value() {
            return expression;
        }
    }

    /// `let _ = value;` (milestone 4 design 3.3): evaluates `value`, of any type, and discards it. Unlike an
    /// [ExpressionStatement], it may be any value, a call of a `Result` included, whose error it ignores: a mapped
    /// exception is discarded with the rest. Lowering turns it into the statements that evaluate the value.
    record Discard(BoundExpression value, SourceSpan span) implements Discarding {}

    /// `let` or `var`: declares the variable and stores its initial value.
    record VariableDeclaration(LocalVariable variable, BoundExpression initializer, SourceSpan span) implements Store {

        @Override
        public BoundExpression value() {
            return initializer;
        }
    }

    /// `variable = value;`.
    record Assignment(LocalVariable variable, BoundExpression value, SourceSpan span) implements Store {}

    /// `variable op= value;`, which lowering turns into an [Assignment] of a [BoundExpression.Binary].
    ///
    /// @param operatorSpan the span of the operator token, where a trap of the operation is reported
    record CompoundAssignment(
            LocalVariable variable,
            BoundBinaryOperator operator,
            BoundExpression value,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements Store {}

    /// A top-level `let` or `var`: stores the initial value of a module variable, at the declaration's place in the
    /// module initialiser. The code generator compiles the initialiser to a method of its own (design 2.4).
    record ModuleVariableDeclaration(ModuleVariableSymbol variable, BoundExpression initializer, SourceSpan span)
            implements ModuleVariableStore {

        @Override
        public BoundExpression value() {
            return initializer;
        }
    }

    /// `variable = value;` for a module variable.
    record ModuleVariableAssignment(ModuleVariableSymbol variable, BoundExpression value, SourceSpan span)
            implements ModuleVariableStore {}

    /// `variable op= value;` for a module variable, which lowering turns into a [ModuleVariableAssignment] of a
    /// [BoundExpression.Binary].
    ///
    /// @param operatorSpan the span of the operator token, where a trap of the operation is reported
    record ModuleVariableCompoundAssignment(
            ModuleVariableSymbol variable,
            BoundBinaryOperator operator,
            BoundExpression value,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements ModuleVariableStore {}

    /// `path = value;` for a global variable.
    record GlobalVariableAssignment(String path, VariableSignature signature, BoundExpression value, SourceSpan span)
            implements GlobalVariableStore {}

    /// `path op= value;` for a global variable, which lowering turns into a [GlobalVariableAssignment] of a
    /// [BoundExpression.Binary].
    ///
    /// @param operatorSpan the span of the operator token, where a trap of the operation is reported
    record GlobalVariableCompoundAssignment(
            String path,
            VariableSignature signature,
            BoundBinaryOperator operator,
            BoundExpression value,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements GlobalVariableStore {}

    /// `receiver.field = value;`, or `Type.field = value;` for a static field (without a receiver).
    record JavaFieldAssignment(
            JavaField field, @Nullable BoundExpression receiver, BoundExpression value, SourceSpan span)
            implements JavaFieldStore {}

    /// `receiver.field op= value;`, or `Type.field op= value;` for a static field (without a receiver), which
    /// lowering turns into a [JavaFieldAssignment] of a [BoundExpression.Binary] that evaluates the receiver once.
    ///
    /// @param operatorSpan the span of the operator token, where a trap of the operation is reported
    record JavaFieldCompoundAssignment(
            JavaField field,
            @Nullable BoundExpression receiver,
            BoundBinaryOperator operator,
            BoundExpression value,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements JavaFieldStore {}

    /// `place = value;` where the place is a field of a struct variable, at any depth (milestone 4 design 1.4). A
    /// compound assignment to a field is bound as the store of the operation on the field's value.
    record FieldStore(FieldPlace place, BoundExpression value, SourceSpan span) implements BoundStatement {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value);
        }
    }

    /// `place = value;` where the place is reached through an element of a collection (milestone 5 design 1.4):
    /// `c[i] = v`, `c[i].f = v`. A compound assignment stores the operation on the place's current value, read by a
    /// [BoundExpression.PlaceValue] in `value`. The indices of the path are evaluated first, in order, then the
    /// value, then the place is resolved for the change.
    record ElementStore(ElementPlace place, BoundExpression value, SourceSpan span) implements BoundStatement {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value);
        }
    }

    /// Writes `value` into element `index` of the column `column` of the storage `storage` (milestone 5 design 5.1),
    /// which only lowering creates: a plain store, with no count changed, at an index checked already; a tag is
    /// stored as its low byte.
    ///
    /// @param storage a read of the local holding the storage
    /// @param index a literal or a read of a local
    record ColumnWrite(
            BoundExpression storage,
            BoundExpression.ColumnAccess column,
            BoundExpression index,
            BoundExpression value,
            SourceSpan span)
            implements Lowered {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value);
        }
    }

    /// The assignment of a whole compound value, scalar by scalar (milestone 4 design 7.5, rule 4), which only lowering
    /// creates: every source is evaluated, left to right, before any target is stored, so that `p = Point { x: p.y,
    /// y: p.x }` reads both fields before it writes either.
    ///
    /// @param targets the places of the scalars, in layout order
    /// @param sources their values, one per target, in the same order
    record ScalarAssignment(List<ScalarPlace> targets, List<BoundExpression> sources, SourceSpan span)
            implements Lowered {

        public ScalarAssignment {
            targets = List.copyOf(targets);
            sources = List.copyOf(sources);
            if (targets.size() != sources.size()) {
                throw new IllegalArgumentException(
                        targets.size() + " targets but " + sources.size() + " sources in a scalar assignment");
            }
        }

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.allCompleteNormally(sources);
        }
    }

    /// A suspension of a coroutine (milestone 10 design 2.3): `wait next;`, `wait seconds;`, `wait n ticks;`, `wait
    /// handle;` or the `wait` of `wait f(args)`, a statement of a coroutine function's body only, which lowering
    /// turns into a [Suspend]; `wait until c;` is bound as a loop of `wait next;`, and the result of `wait f(args)`
    /// as a [BoundExpression.JoinResult] right after it. It completes normally: the coroutine goes on after it when
    /// it resumes.
    ///
    /// @param form which wait
    /// @param operand the seconds, an `f32`, for [WaitForm#SECONDS]; the count, an `i32` or an `i64`, for
    ///     [WaitForm#TICKS]; the handle, a `Coroutine`, for [WaitForm#HANDLE]; the [BoundExpression.Start] of the
    ///     owned child for [WaitForm#CALL]; `null` for [WaitForm#NEXT]
    /// @param until whether it is the `wait next;` of a `wait until c;`, which inspection describes as waiting
    ///     until a condition (milestone 10 design 8)
    record Wait(WaitForm form, @Nullable BoundExpression operand, boolean until, SourceSpan span)
            implements BoundStatement {

        @Override
        public boolean completesNormally() {
            return operand == null || ExpressionCompletion.completesNormally(operand);
        }
    }

    /// The forms of [Wait] (milestone 10 design 2.3).
    enum WaitForm {
        /// `wait next;`: resumes at the next tick.
        NEXT,
        /// `wait seconds;`: resumes at the first tick whose clock reaches the deadline.
        SECONDS,
        /// `wait handle;`: resumes once the coroutine finished, and is cancelled if it ends otherwise.
        HANDLE,
        /// `wait f(args)`: starts the owned child, then waits for it as [#HANDLE] does.
        CALL,
        /// `wait n ticks;`: resumes at the tick `n` after the last one, on a clock in ticks.
        TICKS
    }

    /// A lowered [Wait] (milestone 10 design 4.2, 4.3), which only lowering creates: it records the wait, spills
    /// the frame variables of its live set into the frame and returns from the resume method; the resume of its
    /// state reloads them and goes on after it.
    ///
    /// @param state its state index, from 1, in source order
    /// @param liveSet the frame variables live here (milestone 10 design 4.2), in frame order, which the spill
    ///     and the reload move
    /// @param form which wait
    /// @param operand the operand of the [Wait], lowered; `null` for [WaitForm#NEXT]
    /// @param checksPins whether the borrow checker asserts here that the coroutine's call left nothing on the pin
    ///     stack (milestone 10 design 4.3)
    record Suspend(
            int state,
            List<CoroutineFrameLayout.FrameVariable> liveSet,
            WaitForm form,
            @Nullable BoundExpression operand,
            boolean checksPins,
            SourceSpan span)
            implements Lowered {

        public Suspend {
            liveSet = List.copyOf(liveSet);
        }

        @Override
        public boolean completesNormally() {
            return true;
        }
    }

    /// Releases what a jump leaves (milestone 5 design 5.4 rule 4), which only lowering creates, right before the
    /// jump, or before the register writes of a `return`: each counted local of the blocks left, innermost first,
    /// then the pin stack unwound to the depth recorded by the outermost operation left. The code generator finds
    /// them in its scopes: the blocks inside the loop `target`, or every block for a `return` (`target` `null`).
    record ExitCleanup(@Nullable LoopTarget target, SourceSpan span) implements Lowered {

        @Override
        public boolean completesNormally() {
            return true;
        }
    }

    /// Writes `value` into return register `index` of kind `kind` (milestone 4 design 7.4), just before a function
    /// whose result has more than one scalar returns its first: `value` is a constant or a read of a local, so that
    /// no code runs between the writes and the return.
    record RegisterWrite(ScalarKind kind, int index, BoundExpression value, SourceSpan span) implements Lowered {

        @Override
        public boolean completesNormally() {
            return true;
        }
    }

    /// A call of a Java method or constructor that maps exceptions to results, whose `Result` is materialised
    /// into the scalars of its layout (milestone 4 design 7.8), which only lowering creates: the call's normal
    /// path stores its value into the slots of `Ok`, and its handler a mapped exception, as the error, into those
    /// of `Err`; each stores the neutral value of every other slot and its tag, then both join. An exception the
    /// call does not map traps. The handler resumes with an empty operand stack, so the spilling places this
    /// statement where nothing is pending.
    ///
    /// When nothing reads the error, the handler stores the neutral value in its slot instead: a `string` error
    /// is the exception's message, whose reading runs host code that may throw, so it is read only for a pattern
    /// that tests or binds it, as in milestone 3.
    ///
    /// @param call the mapped call, a [BoundExpression.JavaCall] or [BoundExpression.JavaNew] of a [ResultType]
    ///     with its exception mapping, its operands lowered
    /// @param targets the hidden locals that receive the scalars of the `Result` as [#heldType()] lays them out, in
    ///     layout order, which this statement declares
    /// @param errorRead whether something reads the error
    record MaterialisedCall(BoundExpression call, List<LocalVariable> targets, boolean errorRead, SourceSpan span)
            implements Lowered {

        public MaterialisedCall {
            targets = List.copyOf(targets);
            var mapped = switch (call) {
                case BoundExpression.JavaCall javaCall -> javaCall.mapping() != null;
                case BoundExpression.JavaNew construction -> construction.mapping() != null;
                default -> false;
            };
            if (!mapped || !(call.type() instanceof ResultType)) {
                throw new IllegalArgumentException("not a mapped Java call: " + call);
            }
        }

        /// Returns the linkage constant of the call's exception mapping.
        public MappingConstant mapping() {
            var mapping = call instanceof BoundExpression.JavaCall javaCall
                    ? javaCall.mapping()
                    : ((BoundExpression.JavaNew) call).mapping();
            return requireNonNull(mapping);
        }

        /// Returns the type of the `Result` as the call's handler and normal path store it, whose layout places
        /// `targets`: the call's type, except that a record value is held as the record object, which lowering
        /// then takes apart (milestone 4 design 7.8, 8.2).
        public Type heldType() {
            return heldTypeOf(call);
        }

        /// Returns the [#heldType()] of a materialised call of `call`, a mapped Java call.
        public static Type heldTypeOf(BoundExpression call) {
            return call instanceof BoundExpression.JavaCall javaCall
                    ? JavaTypes.heldCallType(javaCall.method())
                    : call.type();
        }

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(call);
        }
    }

    /// A `match`, or an `if let` with its `else`, compiled from its decision tree (milestone 4 design 7.7),
    /// which only lowering creates. The scrutinee is already in locals: the tree tests their values, each leaf
    /// stores its arm's bindings from them and runs the arm, and a [DecisionTree.Fail] runs `otherwise`.
    ///
    /// Lowering leaves out what no path of the tree reaches: the body of an arm no leaf takes (an arm after an arm
    /// that covers it, or reached only after a guard that cannot complete normally), the guard of an arm no leaf
    /// reaches, and `otherwise` when the tree has no reachable [DecisionTree.Fail].
    ///
    /// @param scrutineeType the type of the scrutinee, whose layout places the values the tree's occurrences name
    /// @param scrutinee the locals that hold the scalars of the scrutinee, in layout order
    /// @param tree the decision tree, whose leaves number the arms from 0 (an `if let`'s block is arm 0)
    /// @param arms the arms, in source order
    /// @param otherwise the block a failed match runs: the `else` of an `if let`, or the rest of its chain; `null`
    ///     when it has none, a failed match then going on after this statement, or when no path fails
    /// @param completesNormally whether a path of the tree reaches the end of an arm, or of `otherwise`
    record LoweredMatch(
            Type scrutineeType,
            List<LocalVariable> scrutinee,
            DecisionTree tree,
            List<MatchArm> arms,
            @Nullable BoundBlock otherwise,
            boolean completesNormally,
            SourceSpan span)
            implements Lowered {

        public LoweredMatch {
            scrutinee = List.copyOf(scrutinee);
            arms = List.copyOf(arms);
        }

        /// An arm of a lowered `match`.
        ///
        /// @param bindings the variables its pattern binds, with their scalar locals; none when no leaf reaches
        ///     it
        /// @param guard its lowered guard; `null` when it has none, or when no leaf reaches it
        /// @param body its lowered body; `null` when no path reaches it
        public record MatchArm(
                List<ArmBinding> bindings,
                @Nullable BoundExpression guard,
                @Nullable BoundBlock body) {

            public MatchArm {
                bindings = List.copyOf(bindings);
            }

            /// Returns the scalar locals of `binding`, one of this arm's variables.
            ///
            /// @throws IllegalArgumentException if this arm does not bind `binding`
            public List<LocalVariable> scalarsOf(LocalVariable binding) {
                for (var armBinding : bindings) {
                    if (armBinding.variable() == binding) {
                        return armBinding.scalars();
                    }
                }
                throw new IllegalArgumentException("the arm does not bind " + binding);
            }
        }

        /// A variable an arm binds and the locals of its scalars, in layout order: the variable itself for a scalar
        /// type.
        public record ArmBinding(LocalVariable variable, List<LocalVariable> scalars) {

            public ArmBinding {
                scalars = List.copyOf(scalars);
            }
        }
    }

    /// An `if` used as a statement; its blocks are statement blocks, and it may have no `else`.
    record If(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, boolean completesNormally, SourceSpan span)
            implements Branching {

        public If {
            arms = List.copyOf(arms);
        }
    }

    /// A `match` used as a statement (milestone 4 design 4.4): the value of its arm's body, if any, is discarded.
    record MatchStatement(BoundExpression scrutinee, List<BoundArm> arms, boolean completesNormally, SourceSpan span)
            implements Branching {

        public MatchStatement {
            arms = List.copyOf(arms);
        }
    }

    /// A block used as a statement.
    record BlockStatement(BoundBlock block) implements BoundStatement {

        @Override
        public SourceSpan span() {
            return block.span();
        }

        @Override
        public boolean completesNormally() {
            return block.completesNormally();
        }
    }

    /// `while condition { body }`, which lowering turns into a [Loop].
    ///
    /// @param constantTrue whether the condition is a constant `true`, which makes the loop end only through a
    ///     `break`
    record While(
            LoopTarget target,
            BoundExpression condition,
            BoundBlock body,
            boolean constantTrue,
            boolean completesNormally,
            SourceSpan span)
            implements Looping {}

    /// `for variable in start..end { body }`, or `start..=end` when `inclusive`, which lowering turns into a [Loop].
    /// A `for` loop completes normally when its bounds do, since its range may be empty (design 4).
    record For(
            LoopTarget target,
            LocalVariable variable,
            BoundExpression start,
            BoundExpression end,
            boolean inclusive,
            BoundBlock body,
            SourceSpan span)
            implements Looping {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(start) && ExpressionCompletion.completesNormally(end);
        }
    }

    /// The loop every script loop is lowered to: while the condition holds (forever without one), run the body, then
    /// the step. `continue` goes to the step.
    ///
    /// @param condition the condition tested before each iteration, or `null` for a loop that ends only through a
    ///     `break`
    /// @param step statements run after the body and after each `continue`
    /// @param range the range of a loop lowered from `for i in a..b` or `a..=b`, `null` for any other loop
    record Loop(
            LoopTarget target,
            @Nullable BoundExpression condition,
            BoundBlock body,
            List<BoundStatement> step,
            @Nullable LoopRange range,
            boolean completesNormally,
            SourceSpan span)
            implements Looping {

        public Loop {
            step = List.copyOf(step);
        }
    }

    /// The range of a [Loop] that lowering made from `for i in a..b` or `for i in a..=b`: its loop variable, which
    /// the body cannot assign, the hidden local holding the end, both set before the loop starts, and whether the
    /// end is included. So its iterations are known when it starts, which a metered compile charges then when the
    /// body cannot leave the loop early (milestone 8 design EB2).
    record LoopRange(LocalVariable variable, LocalVariable end, boolean inclusive) {}

    /// `for element in collection { body }` or `for index, element in collection { body }` over an array or a list, or
    /// `for key, value in map { body }` (milestone 5 design 1.5), which lowering turns into a [CollectionLoop]. The
    /// collection is evaluated once; a loop without `var` iterates the value it has then (design 3.1 rule 6), and a
    /// `for var` loop the place it is, pinned, its element an alias of each element in turn (rule 2). It completes
    /// normally when its collection does, since the collection may be empty.
    ///
    /// @param index the index variable, or `null` when the loop has none or names it `_`; a map loop's key variable
    /// @param element the element variable, or `null` when the loop names it `_`; that of a `for var` loop is an
    ///     [LocalVariable.LocalKind#ALIAS]
    /// @param place the place a `for var` loop iterates, whose path holds the indices `collection` reads; `null`
    ///     for a loop without `var`
    record CollectionFor(
            LoopTarget target,
            @Nullable LocalVariable index,
            @Nullable LocalVariable element,
            BoundExpression collection,
            @Nullable ElementPlace place,
            BoundBlock body,
            SourceSpan span)
            implements Looping {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(collection);
        }
    }

    /// The counted loop over the elements of a storage that a [CollectionFor] becomes (milestone 5 design 5.2), which
    /// only lowering creates: `index` runs from 0 to the storage's length, read once, and the body reads the
    /// element's scalars through the [BoundExpression.ColumnRead]s of `storage` at `index`, whose columns are
    /// fetched once, before the first iteration. Nothing changes the storage while the loop runs: lowering holds it
    /// in an immutable local, an owned value or a protection. `continue` goes to the increment of `index`.
    ///
    /// @param storage the local holding the storage, which the loop never assigns
    /// @param index the index, the script's index variable or a hidden local, which only the loop assigns
    record CollectionLoop(
            LoopTarget target, LocalVariable storage, LocalVariable index, BoundBlock body, SourceSpan span)
            implements Looping {

        /// The loop ends when its index reaches the length, whatever its body does.
        @Override
        public boolean completesNormally() {
            return true;
        }
    }

    /// `return;` or `return value;`.
    record Return(@Nullable BoundExpression value, SourceSpan span) implements Jump {}

    record Break(LoopTarget target, SourceSpan span) implements Jump {}

    record Continue(LoopTarget target, SourceSpan span) implements Jump {}
}
