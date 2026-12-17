package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;
import static be.imgn.script.internal.lowering.Completion.conditionAsElse;
import static be.imgn.script.internal.lowering.Completion.firstConditionThatCannotComplete;
import static be.imgn.script.internal.lowering.Completion.orNever;
import static be.imgn.script.internal.lowering.Completion.sequence;

import be.imgn.script.internal.compiler.CanonicalSyntax;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaValueType;
import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinTable;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineFrameLayout.FrameRole;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.JavaTypes;
import be.imgn.script.internal.semantics.LambdaForm;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.LoopJumps;
import be.imgn.script.internal.semantics.Operands;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Rewrites a checked module into the constructs the code generator emits (design 9.3):
///
/// - a `while` becomes a [BoundStatement.Loop], without a condition when the condition is a constant `true`;
/// - a `for` over a range becomes a block that declares its variables and runs a [BoundStatement.Loop], and one
///   over an array or a list a block that holds its collection and runs a [BoundStatement.CollectionLoop];
/// - a compound assignment `x op= e`, of a local, a module or a global variable, becomes the assignment
///   `x = x op e`, and one of a Java field stores its receiver in a hidden variable first, so that it is evaluated
///   once;
/// - statements that cannot be reached, and the value of a block whose end cannot be reached, are dropped: the
///   checker has checked them, and the JVM has no use for them;
/// - an expression that cannot complete normally (it always evaluates a block or an `if` that cannot) becomes a block
///   of the operands evaluated up to that one, and a statement made of such an expression keeps only that block, so
///   that no code follows what cannot complete: the emitter never emits dead code, which the Class-File API
///   rejects;
/// - values of compound types are taken apart into their scalars by [ScalarExpansion] (milestone 4 design 7.5);
/// - a `match`, and an `if let` that a decision tree tests, become lowered matches ([MatchLowering], design 7.7);
/// - last, over each function body, the module initialiser and a snippet, [Spiller] places every Java call that maps
///   exceptions to results and every loop on an empty operand stack (design 7.5, rule 8).
///
/// The lowered tree uses the bound tree's types; the code generator rejects the nodes lowering removes.
///
/// Like every stage that walks the tree recursively, it uses plain loops rather than streams in the recursion: each
/// stream adds several stack frames per nesting level, which the nesting limit's stack budget cannot afford (design
/// 8.4).
public final class Lowerer {

    private final ScalarExpansion expansion;
    private final CompilerSettings settings;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;
    private final CompoundOwnership ownership;
    private final LambdaLowering lambdas;

    /// The frame variables of the coroutine function whose body is being lowered (milestone 10 design 4.2);
    /// `null` outside such a body.
    private @Nullable CoroutineFrames coroutineFrames;

    private Lowerer(PatternResults patterns, CompilerSettings settings, SourceText source) {
        this.expansion = new ScalarExpansion(new Layouts(), this, patterns);
        this.settings = settings;
        this.frames = new OwnershipFrames(settings.borrowChecks(), source, expansion.layouts());
        this.collections = new CollectionLowering(this, expansion, frames);
        this.ownership = new CompoundOwnership(expansion.layouts(), frames, expansion, this);
        this.lambdas = new LambdaLowering(this, expansion, frames);
    }

    /// Returns the lowering of lambdas (milestone 6 design 2.1, F4).
    LambdaLowering lambdas() {
        return lambdas;
    }

    /// Returns the lowering of collection values and of the stores that hold them (milestone 5 design 5.4).
    CollectionLowering collections() {
        return collections;
    }

    /// Returns the ownership of the collections that compound values hold (milestone 5 design 2.3).
    CompoundOwnership ownership() {
        return ownership;
    }

    /// Returns the result locals of block, `if` and `match` values.
    ResultLocals resultLocals() {
        return expansion.resultLocals();
    }

    /// Returns the settings of the compilation: whether the lowered code calls the borrow checker.
    CompilerSettings settings() {
        return settings;
    }

    /// Lowers a checked module, compiled with the settings `settings` for an engine whose struct records are
    /// `structRecords`: a function's compound parameters become their scalars (milestone 4 design 7.3); each
    /// exported function whose compound types are all structs with a primary record gets its host bridge (design
    /// 8.3), after the module's functions; and the initialiser of each compound module variable becomes a function
    /// of its own, after those.
    public static BoundModule lower(BoundModule module, StructRecords structRecords, CompilerSettings settings) {
        var lowerer = new Lowerer(module.patterns(), settings, module.source());
        var functions = new ArrayList<BoundFunction>();
        for (var function : module.functions()) {
            functions.add(lowerer.lowerFunction(function));
        }
        for (var lambda : module.lambdas()) {
            if (lambda.form() != LambdaForm.INLINED) {
                functions.add(lowerer.lambdas.lift(lambda));
            }
        }
        var bridges = lowerer.expansion.bridges();
        for (var function : module.functions()) {
            var symbol = function.symbol();
            if (symbol.exported() && HostBridges.isBridged(symbol, structRecords)) {
                functions.add(bridges.bridgeOf(symbol, function.parameters(), structRecords));
            }
        }
        lowerer.collections.enterBody(lowerer.collections.handlesCollections(module.statements()));
        var statements = lowerer.lowerTopLevelStatements(module.statements());
        lowerer.collections.exitBody();
        for (var initializer : lowerer.expansion.initializers()) {
            functions.add(new BoundFunction(
                    initializer.symbol(), initializer.parameters(), Spiller.lowerBlock(initializer.body())));
        }
        return new BoundModule(
                module.moduleName(),
                module.source(),
                module.types(),
                functions,
                List.of(),
                statements,
                module.exports(),
                module.dependencies(),
                module.imports(),
                module.interfaceUses(),
                module.publications(),
                module.patterns());
    }

    /// Lowers a checked snippet with the settings `settings`: its body like a block's, except that a struct
    /// result becomes the record object the host receives it as (milestone 4 design 8.3), which the lowered
    /// snippet returns.
    public static BoundSnippet lower(BoundSnippet snippet, CompilerSettings settings) {
        var lowerer = new Lowerer(snippet.patterns(), settings, snippet.source());
        var record = snippet.resultRecord();
        lowerer.collections.enterBody(lowerer.collections.handlesCollections(snippet.body()));
        var body =
                record == null ? lowerer.lowerBlock(snippet.body()) : lowerer.lowerRecordResult(snippet.body(), record);
        lowerer.collections.exitBody();
        var functions = new ArrayList<BoundFunction>();
        for (var lambda : snippet.lambdas()) {
            if (lambda.form() != LambdaForm.INLINED) {
                functions.add(lowerer.lambdas.lift(lambda));
            }
        }
        var resultType = record == null ? snippet.resultType() : JavaTypes.recordObjectType(record, false);
        return new BoundSnippet(
                snippet.source(),
                Spiller.lowerBlock(body),
                resultType,
                record,
                functions,
                List.of(),
                snippet.dependencies(),
                snippet.patterns(),
                snippet.consoleResult());
    }

    /// Lowers `function`, a function of the module: its parameters, its body, and the frame of a coroutine
    /// function (milestone 10 design 4.2).
    private BoundFunction lowerFunction(BoundFunction function) {
        var parameters = expansion.parameters(function.parameters());
        var coroutine = function.symbol().coroutine()
                ? new CoroutineFrames(
                        function.parameters(), expansion.layouts(), expansion::scalarsOf, settings.borrowChecks())
                : null;
        coroutineFrames = coroutine;
        collections.enterBody(collections.handlesCollections(function.body()));
        var body = lowerBlock(function.body());
        collections.exitBody();
        coroutineFrames = null;
        var frame = coroutine == null ? null : coroutine.layout();
        if (frame != null) {
            frame = frame.withFingerprint(CanonicalSyntax.coroutineFingerprintOf(function.symbol(), frame));
        }
        return new BoundFunction(function.symbol(), parameters, Spiller.lowerBlock(body), frame);
    }

    /// Lowers `body`, the body of a snippet whose struct value the host receives as an instance of `recordClass`:
    /// its statements, then the value's scalars, stored in hidden locals unless all are literals or reads of
    /// locals, then the record built from them, the block's value. So every register is read before the record's
    /// constructor runs (design 8.3), and a constructor's trap reports the value's line.
    private BoundBlock lowerRecordResult(BoundBlock body, Class<?> recordClass) {
        var value = body.value();
        if (value == null || !Layouts.isCompound(value.type())) {
            // A value that never completes, which the checker accepts for any type, has no record to build.
            return lowerBlock(body);
        }
        var lowered = lowerBody(body.statements(), value);
        var statements = new ArrayList<>(lowered.statements());
        if (!Completion.endsNormally(statements)) {
            return new BoundBlock(statements, null, false, body.span());
        }
        var frame = frames.open(value.span());
        var record = frames.closeExpansion(frame, expansion.records().toRecord(value, recordClass, value.span()));
        statements.addAll(record.prelude());
        if (!record.completes()) {
            return new BoundBlock(statements, null, false, body.span());
        }
        var result = record.scalars().getFirst();
        var releases = releasesAfterValue(lowered, body.span());
        if (!releases.isEmpty()) {
            var local = new LocalVariable("value", result.type(), LocalKind.HIDDEN, value.span());
            statements.add(new BoundStatement.VariableDeclaration(local, result, value.span()));
            statements.addAll(releases);
            result = new BoundExpression.LocalRead(local, value.span());
        }
        return new BoundBlock(statements, result, true, body.span());
    }

    /// Lowers the statements of a block; a statement of a compound value becomes several, whose hidden locals are
    /// declared in a block of their own ([StatementScopes]). Lowering stops after a statement that cannot complete
    /// normally once lowered, which the checker may count as one that can: a `match` whose arms that complete no
    /// path reaches (see [MatchLowering]).
    List<BoundStatement> lowerStatements(List<BoundStatement> statements) {
        return lowerBody(statements, null).statements();
    }

    /// Lowers the statements of a block whose value is `value`, if any, as [#lowerStatements(List)] does: each in an
    /// operation frame of its own (milestone 5 design 5.4 rule 1), and each counted local released after its last
    /// mention (R5); those that the value mentions are returned, for release after the value.
    LoweredBody lowerBody(List<BoundStatement> statements, @Nullable BoundExpression value) {
        return lowerBody(statements, value, List.of());
    }

    /// Lowers the statements of a block whose value is `value`, if any, as [#lowerBody(List, BoundExpression)]
    /// does, the block being the body of an arm whose pattern binds `bindings`, which are released after their last
    /// mention too (milestone 5 design 1.7).
    LoweredBody lowerBody(
            List<BoundStatement> statements, @Nullable BoundExpression value, List<LocalVariable> bindings) {
        var coroutine = coroutineFrames;
        if (coroutine != null) {
            coroutine.enterBlock();
            for (var binding : bindings) {
                coroutine.declare(binding);
            }
        }
        var mentions = LastMentions.of(statements, value, bindings, ownership::holdsCountedReferences);
        var lowered = new ArrayList<BoundStatement>();
        for (var local : mentions.atStart()) {
            lowered.addAll(ownership.releasesOf(local, local.declarationSpan()));
            releaseFrameVariable(local);
        }
        for (var index = 0; index < statements.size(); index++) {
            var statement = statements.get(index);
            var frame = frames.open(statement.span());
            var parts = new ArrayList<>(frames.closeStatements(frame, lowerOne(statement)));
            declareFrameVariable(statement);
            if (Completion.endsNormally(parts)) {
                for (var local : mentions.afterStatement().get(index)) {
                    parts.addAll(ownership.releasesOf(local, statement.span()));
                    releaseFrameVariable(local);
                }
            }
            var part = index == statements.size() - 1 ? parts : StatementScopes.scoped(statement, parts);
            lowered.addAll(part);
            if (!statement.completesNormally() || !Completion.endsNormally(part)) {
                break;
            }
        }
        if (coroutine != null) {
            coroutine.exitBlock();
        }
        return new LoweredBody(lowered, mentions.afterValue());
    }

    /// Returns the frame variables of the coroutine function whose body is being lowered (milestone 10 design 4.2),
    /// `null` outside such a body.
    @Nullable
    CoroutineFrames coroutineFrames() {
        return coroutineFrames;
    }

    /// Records the variable `statement` declares, if it declares one, in the frame variables of the coroutine body
    /// being lowered, if any: a local bound to a direct lambda has no value of its own, and the snapshots of its
    /// captures live as long as it does instead (milestone 10 design 4.2).
    private void declareFrameVariable(BoundStatement statement) {
        var coroutine = coroutineFrames;
        if (coroutine != null && statement instanceof BoundStatement.VariableDeclaration declaration) {
            var variable = declaration.variable();
            var snapshots = lambdas.snapshotsOfDirect(variable);
            if (snapshots == null) {
                coroutine.declare(variable);
            } else {
                for (var snapshot : snapshots) {
                    coroutine.declare(snapshot);
                }
            }
        }
    }

    /// Records that R5 released `local` in the frame variables of the coroutine body being lowered, if any: the
    /// snapshots of a local bound to a direct lambda go with it.
    private void releaseFrameVariable(LocalVariable local) {
        var coroutine = coroutineFrames;
        if (coroutine == null) {
            return;
        }
        var snapshots = lambdas.snapshotsOfDirect(local);
        if (snapshots == null) {
            coroutine.release(local);
        } else {
            for (var snapshot : snapshots) {
                coroutine.release(snapshot);
            }
        }
    }

    /// Returns the releases, after the value of a block at `span`, of the counted locals its value mentions last.
    List<BoundStatement> releasesAfterValue(LoweredBody body, SourceSpan span) {
        var releases = new ArrayList<BoundStatement>();
        for (var local : body.afterValue()) {
            releases.addAll(ownership.releasesOf(local, span));
        }
        return releases;
    }

    /// Lowers `statement` into the statements it becomes.
    List<BoundStatement> lowerOne(BoundStatement statement) {
        var special = lowerSpecial(statement);
        if (special != null) {
            return special;
        }
        if (ScalarExpansion.handles(statement)) {
            return expansion.lowerStatement(statement);
        }
        return List.of(lowerStatement(statement));
    }

    /// Returns the statements `statement` becomes if a lowering of its own takes it: a `return` of an inlined
    /// lambda's body, the declaration of a `let` local bound to a direct lambda, or a statement that stores,
    /// discards or leaves collection values; `null` otherwise.
    private @Nullable List<BoundStatement> lowerSpecial(BoundStatement statement) {
        var inlinedReturn = collections.functionMembers().lowerReturn(statement);
        if (inlinedReturn != null) {
            return inlinedReturn;
        }
        if (statement instanceof BoundStatement.VariableDeclaration declaration) {
            var direct = lambdas.declareDirect(declaration);
            if (direct != null) {
                return direct;
            }
        }
        return collections.lowerStatement(statement);
    }

    /// Lowers and spills the top-level statements of a module, as [#lowerStatements(List)] does, except that the
    /// statements a statement of a compound value, or one that spills, becomes are kept together in a block: the
    /// module initialiser may be split into several methods between two top-level statements (`ModuleSizeCheck`),
    /// never between a call and the reads of its return registers, nor between a hidden local and its use.
    private List<BoundStatement> lowerTopLevelStatements(List<BoundStatement> statements) {
        var lowered = new ArrayList<BoundStatement>();
        for (var statement : statements) {
            var part = Spiller.lowerStatements(lowerStatements(List.of(statement)));
            addTogether(lowered, part, statement.span());
            if (!statement.completesNormally() || !Completion.endsNormally(part)) {
                break;
            }
        }
        return lowered;
    }

    /// Adds `statements` to `lowered` as one statement: itself when there is one, a block of them when there are more.
    private static void addTogether(List<BoundStatement> lowered, List<BoundStatement> statements, SourceSpan span) {
        if (statements.size() == 1) {
            lowered.add(statements.getFirst());
        } else if (!statements.isEmpty()) {
            var completes = statements.getLast().completesNormally();
            lowered.add(new BoundStatement.BlockStatement(new BoundBlock(statements, null, completes, span)));
        }
    }

    private BoundStatement lowerStatement(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Discarding discarding ->
                asStatement(lowerExpression(discarding.value()), discarding.span());
            case BoundStatement.Store store -> lowerStore(store);
            case BoundStatement.ModuleVariableStore store -> lowerModuleVariableStore(store);
            case BoundStatement.GlobalVariableStore store -> lowerGlobalVariableStore(store);
            case BoundStatement.JavaFieldStore store -> lowerJavaFieldStore(store);
            case BoundStatement.FieldStore _, BoundStatement.ElementStore _, BoundStatement.Lowered _ ->
                throw notLowered(statement);
            case BoundStatement.Branching branching -> lowerBranching(branching);
            case BoundStatement.BlockStatement block -> new BoundStatement.BlockStatement(lowerBlock(block.block()));
            case BoundStatement.Looping loop -> lowerLoop(loop);
            case BoundStatement.Jump jump -> lowerJump(jump);
            case BoundStatement.Wait wait -> lowerWait(wait);
        };
    }

    /// Lowers a `wait` of a coroutine body into its suspension (milestone 10 design 4.2): its operand, then its
    /// state index and live set.
    private BoundStatement lowerWait(BoundStatement.Wait wait) {
        var coroutine = Objects.requireNonNull(coroutineFrames, "a 'wait' outside a coroutine body");
        var operand = wait.operand();
        var loweredOperand = operand == null ? null : lowerExpression(operand);
        return coroutine.suspend(wait, loweredOperand, frames.lineOf(wait.span()));
    }

    private BoundStatement lowerBranching(BoundStatement.Branching branching) {
        return switch (branching) {
            case BoundStatement.If ifStatement ->
                MatchLowering.hasPatternMatch(ifStatement.arms())
                        ? expansion.matches().lowerIfStatement(ifStatement)
                        : lowerIf(ifStatement);
            case BoundStatement.MatchStatement match -> expansion.matches().lowerStatement(match);
        };
    }

    private BoundStatement lowerJump(BoundStatement.Jump jump) {
        if (jump instanceof BoundStatement.Return returnStatement) {
            var value = returnStatement.value();
            if (value == null) {
                return jump;
            }
            var lowered = lowerExpression(value);
            return completes(lowered)
                    ? new BoundStatement.Return(lowered, returnStatement.span())
                    : asStatement(lowered, returnStatement.span());
        }
        return jump;
    }

    /// A store whose value cannot complete normally is never made: only its value remains.
    private BoundStatement lowerStore(BoundStatement.Store store) {
        return switch (store) {
            case BoundStatement.VariableDeclaration declaration -> {
                var initializer = lowerExpression(declaration.initializer());
                yield completes(initializer)
                        ? new BoundStatement.VariableDeclaration(
                                declaration.variable(), initializer, declaration.span())
                        : asStatement(initializer, declaration.span());
            }
            case BoundStatement.Assignment assignment -> {
                var value = lowerExpression(assignment.value());
                yield completes(value)
                        ? new BoundStatement.Assignment(assignment.variable(), value, assignment.span())
                        : asStatement(value, assignment.span());
            }
            case BoundStatement.CompoundAssignment compound -> lowerCompoundAssignment(compound);
        };
    }

    /// A store in a module variable lowers like a local's: one whose value cannot complete normally is never made, and
    /// `x op= e` becomes `x = x op e`. A declaration whose initialiser cannot complete keeps only its initialiser,
    /// inline in the module initialiser, where nothing follows it: the variable then gets no initialiser method.
    private BoundStatement lowerModuleVariableStore(BoundStatement.ModuleVariableStore store) {
        return switch (store) {
            case BoundStatement.ModuleVariableDeclaration declaration -> {
                // The initialiser runs in a method of its own, so its frame ends inside it.
                var frame = frames.open(declaration.initializer().span());
                var initializer = frames.close(frame, lowerExpression(declaration.initializer()));
                yield completes(initializer)
                        ? new BoundStatement.ModuleVariableDeclaration(
                                declaration.variable(), initializer, declaration.span())
                        : asStatement(initializer, declaration.span());
            }
            case BoundStatement.ModuleVariableAssignment assignment -> {
                var value = lowerExpression(assignment.value());
                yield completes(value)
                        ? new BoundStatement.ModuleVariableAssignment(assignment.variable(), value, assignment.span())
                        : asStatement(value, assignment.span());
            }
            case BoundStatement.ModuleVariableCompoundAssignment compound -> {
                var variable = compound.variable();
                var read = new BoundExpression.ModuleVariableRead(variable, compound.span());
                var value = lowerExpression(compound.value());
                var operation = orNever(
                        new BoundExpression.Binary(
                                compound.operator(),
                                read,
                                value,
                                variable.type(),
                                compound.operatorSpan(),
                                compound.span()),
                        List.of(read, value));
                yield completes(operation)
                        ? new BoundStatement.ModuleVariableAssignment(variable, operation, compound.span())
                        : asStatement(operation, compound.span());
            }
        };
    }

    /// A store in a global variable lowers like a module variable's.
    private BoundStatement lowerGlobalVariableStore(BoundStatement.GlobalVariableStore store) {
        var path = store.path();
        var signature = store.signature();
        var value = lowerExpression(store.value());
        if (store instanceof BoundStatement.GlobalVariableCompoundAssignment compound) {
            var read = new BoundExpression.GlobalVariableRead(path, signature, compound.span());
            value = orNever(
                    new BoundExpression.Binary(
                            compound.operator(),
                            read,
                            value,
                            signature.type(),
                            compound.operatorSpan(),
                            compound.span()),
                    List.of(read, value));
        }
        return completes(value)
                ? new BoundStatement.GlobalVariableAssignment(path, signature, value, store.span())
                : asStatement(value, store.span());
    }

    /// A store in a Java field (milestone 3 design 4.1) lowers its receiver, if any, and its value, which for a field
    /// of a record type is the record built from the struct (milestone 4 design 8.2). `Type.f op= e` becomes
    /// `Type.f = Type.f op e`, and `r.f op= e` stores `r` in a hidden variable, so that the receiver is evaluated
    /// once, before the field is read: `{ receiver = r; receiver.f = receiver.f op e; }`.
    private BoundStatement lowerJavaFieldStore(BoundStatement.JavaFieldStore store) {
        if (store.field().type() instanceof JavaValueType.StructRecord
                && store instanceof BoundStatement.JavaFieldAssignment assignment) {
            var statements = expansion.lowerRecordFieldStore(assignment);
            return statements.size() == 1
                    ? statements.getFirst()
                    : new BoundStatement.BlockStatement(
                            new BoundBlock(statements, null, Completion.endsNormally(statements), store.span()));
        }
        var receiver = store.receiver();
        var loweredReceiver = receiver == null ? null : lowerExpression(receiver);
        var value = lowerExpression(store.value());
        if (!(store instanceof BoundStatement.JavaFieldCompoundAssignment compound)) {
            return javaFieldAssignment(store.field(), loweredReceiver, value, store.span());
        }
        return loweredReceiver == null
                ? javaFieldOperation(compound, null, value)
                : javaFieldOperationOnHiddenReceiver(compound, loweredReceiver, value);
    }

    /// Lowers `r.f op= e` with its receiver `r` and value `e` lowered: `r` is stored in a hidden variable, through
    /// which the field is read and stored.
    private BoundStatement javaFieldOperationOnHiddenReceiver(
            BoundStatement.JavaFieldCompoundAssignment compound, BoundExpression receiver, BoundExpression value) {
        var span = compound.span();
        if (!completes(receiver)) {
            return asStatement(receiver, span);
        }
        var hiddenReceiver = new LocalVariable("receiver", receiver.type(), LocalKind.HIDDEN, span);
        var storeThroughHidden =
                javaFieldOperation(compound, new BoundExpression.LocalRead(hiddenReceiver, span), value);
        var statements =
                List.of(new BoundStatement.VariableDeclaration(hiddenReceiver, receiver, span), storeThroughHidden);
        return new BoundStatement.BlockStatement(
                new BoundBlock(statements, null, storeThroughHidden.completesNormally(), span));
    }

    /// Returns the store of `receiver.f op value` in the field `f` of `receiver`, or of the class when `receiver`
    /// is `null`; `receiver` is a read of a hidden variable, which reading twice changes nothing.
    private BoundStatement javaFieldOperation(
            BoundStatement.JavaFieldCompoundAssignment compound,
            @Nullable BoundExpression receiver,
            BoundExpression value) {
        var field = compound.field();
        var span = compound.span();
        var read = new BoundExpression.JavaFieldRead(field, receiver, span);
        var operation = orNever(
                new BoundExpression.Binary(
                        compound.operator(), read, value, read.type(), compound.operatorSpan(), span),
                List.of(read, value));
        return javaFieldAssignment(field, receiver, operation, span);
    }

    /// Returns the store of the lowered `value` in `field`, after its lowered `receiver`, if any. When one of them
    /// cannot complete normally, the store is never made: only the operands up to that one remain.
    private BoundStatement javaFieldAssignment(
            JavaField field, @Nullable BoundExpression receiver, BoundExpression value, SourceSpan span) {
        var store = new BoundStatement.JavaFieldAssignment(field, receiver, value, span);
        var operands = Operands.of(store);
        for (var operand : operands) {
            if (!completes(operand)) {
                return asStatement(sequence(operands, BuiltinType.UNIT, span), span);
            }
        }
        return store;
    }

    /// `x op= e` is `x = x op e`; the operation keeps the operator's span, so that a trap reports its line.
    private BoundStatement lowerCompoundAssignment(BoundStatement.CompoundAssignment compound) {
        var variable = compound.variable();
        var read = new BoundExpression.LocalRead(variable, compound.span());
        var value = lowerExpression(compound.value());
        var operation = orNever(
                new BoundExpression.Binary(
                        compound.operator(), read, value, variable.type(), compound.operatorSpan(), compound.span()),
                List.of(read, value));
        return completes(operation)
                ? new BoundStatement.Assignment(variable, operation, compound.span())
                : asStatement(operation, compound.span());
    }

    /// Lowers an `if` statement; a condition that cannot complete normally ends it (see [Completion#conditionAsElse]).
    private BoundStatement lowerIf(BoundStatement.If ifStatement) {
        var arms = lowerArms(ifStatement.arms());
        var elseSyntax = ifStatement.elseBlock();
        var elseBlock = elseSyntax == null ? null : lowerBlock(elseSyntax);
        var cut = firstConditionThatCannotComplete(arms);
        if (cut == 0) {
            return asStatement(arms.getFirst().condition().head(), ifStatement.span());
        }
        if (cut > 0) {
            elseBlock = conditionAsElse(arms.get(cut));
            arms = arms.subList(0, cut);
        }
        var completes = ifStatement.completesNormally() && ExpressionCompletion.ifCompletesNormally(arms, elseBlock);
        return new BoundStatement.If(arms, elseBlock, completes, ifStatement.span());
    }

    private BoundStatement lowerLoop(BoundStatement.Looping loop) {
        return switch (loop) {
            case BoundStatement.While whileLoop -> {
                var condition = whileLoop.constantTrue() ? null : lowerWhileCondition(whileLoop.condition());
                if (condition != null && !completes(condition)) {
                    yield asStatement(condition, whileLoop.span());
                }
                var body = lowerBlock(whileLoop.body());
                // A loop without condition ends only through a break, which may be gone from the lowered body.
                var completesNormally = whileLoop.completesNormally()
                        && (condition != null || LoopJumps.breaksOut(body, whileLoop.target()));
                yield new BoundStatement.Loop(
                        whileLoop.target(), condition, body, List.of(), null, completesNormally, whileLoop.span());
            }
            case BoundStatement.For forLoop -> lowerFor(forLoop);
            case BoundStatement.CollectionFor forLoop -> lowerCollectionFor(forLoop);
            case BoundStatement.Loop lowered -> lowered;
            case BoundStatement.CollectionLoop lowered -> lowered;
        };
    }

    /// `for i in a..b` stores `a` in the loop variable and `b` in a hidden variable, both evaluated once, left to
    /// right; then it loops while `i < end`, with the step `i = i + 1`. `for i in a..=b` tests `i <= end` once,
    /// before a loop without condition whose step leaves the loop when `i == end`, before the increment, so that
    /// `i` never passes `i32.max`. So the step never overflows: it is the wrapping addition, a plain `iadd`, rather
    /// than the trapping operator. All this code has the span of the `for`: it is attributed to the header's line.
    private BoundStatement lowerFor(BoundStatement.For forLoop) {
        var span = forLoop.span();
        var variable = forLoop.variable();
        var end = new LocalVariable("end", BuiltinType.I32, LocalKind.HIDDEN, span);
        var target = forLoop.target();
        var coroutine = coroutineFrames;
        if (coroutine != null) {
            coroutine.enterBlock();
            var ordinal = coroutine.nextOrdinal();
            if (variable.isHidden()) {
                coroutine.declareHidden(variable, ordinal, FrameRole.PLAIN, null);
            } else {
                coroutine.declare(variable);
            }
            coroutine.declareHidden(end, ordinal, FrameRole.PLAIN, null);
        }
        var body = lowerBlock(forLoop.body());
        if (coroutine != null) {
            coroutine.exitBlock();
        }
        var step = new BoundExpression.BuiltinCall(
                BuiltinTable.wrappingI32("wrappingAdd"),
                List.of(new BoundExpression.LocalRead(variable, span), new BoundExpression.IntegerLiteral(1, span)),
                span);
        var increment = new BoundStatement.Assignment(variable, step, span);
        var start = lowerExpression(forLoop.start());
        var endBound = lowerExpression(forLoop.end());
        if (!completes(start) || !completes(endBound)) {
            return asStatement(sequence(List.of(start, endBound), BuiltinType.I32, span), span);
        }
        var statements = new ArrayList<BoundStatement>();
        statements.add(new BoundStatement.VariableDeclaration(variable, start, span));
        statements.add(new BoundStatement.VariableDeclaration(end, endBound, span));
        var endValue = new BoundExpression.LocalRead(end, span);
        if (forLoop.inclusive()) {
            var leaveAtEnd = new BoundStatement.If(
                    List.of(new BoundIfArm(
                            operation(BoundBinaryOperator.I32_EQUAL, variable, endValue, span),
                            new BoundBlock(List.of(new BoundStatement.Break(target, span)), null, false, span))),
                    null,
                    true,
                    span);
            var range = new BoundStatement.LoopRange(variable, end, true);
            var loop = new BoundStatement.Loop(target, null, body, List.of(leaveAtEnd, increment), range, true, span);
            statements.add(new BoundStatement.If(
                    List.of(new BoundIfArm(
                            operation(BoundBinaryOperator.I32_LESS_OR_EQUAL, variable, endValue, span),
                            new BoundBlock(List.of(loop), null, true, span))),
                    null,
                    true,
                    span));
        } else {
            var condition = operation(BoundBinaryOperator.I32_LESS, variable, endValue, span);
            var range = new BoundStatement.LoopRange(variable, end, false);
            statements.add(new BoundStatement.Loop(target, condition, body, List.of(increment), range, true, span));
        }
        return new BoundStatement.BlockStatement(new BoundBlock(statements, null, true, span));
    }

    /// Lowers a loop over an array or a list ([CollectionLoops]) into a block.
    private BoundStatement lowerCollectionFor(BoundStatement.CollectionFor forLoop) {
        var statements = collections.loops().lower(forLoop);
        var completes = Completion.endsNormally(statements);
        return new BoundStatement.BlockStatement(new BoundBlock(statements, null, completes, forLoop.span()));
    }

    /// Lowers the condition of a `while` in an operation frame of its own, which ends at each test: what the
    /// condition owns is released before the body runs, or the loop ends.
    private BoundExpression lowerWhileCondition(BoundExpression condition) {
        var frame = frames.open(condition.span());
        return frames.close(frame, lowerExpression(condition));
    }

    /// Returns `variable operator right`: an `i32` comparison of the `for` lowering.
    private static BoundExpression operation(
            BoundBinaryOperator operator, LocalVariable variable, BoundExpression right, SourceSpan span) {
        return new BoundExpression.Binary(
                operator, new BoundExpression.LocalRead(variable, span), right, BuiltinType.BOOL, span, span);
    }

    /// Lowers the head of `condition`; a pattern match is lowered with its `if` by [MatchLowering].
    BoundCondition lowerCondition(BoundCondition condition) {
        if (condition instanceof BoundCondition.PatternMatch) {
            throw notLowered(condition);
        }
        return condition.withHead(lowerExpression(condition.head()));
    }

    private List<BoundIfArm> lowerArms(List<BoundIfArm> arms) {
        var lowered = new ArrayList<BoundIfArm>();
        for (var arm : arms) {
            lowered.add(new BoundIfArm(lowerCondition(arm.condition()), lowerBlock(arm.block())));
        }
        return lowered;
    }

    /// Lowers a block; the value of a block whose statements cannot all complete is dropped, since it is never
    /// computed, and a value that cannot complete normally becomes the block's last statement.
    BoundBlock lowerBlock(BoundBlock block) {
        var value = block.value();
        var body = lowerBody(block.statements(), value);
        var statements = new ArrayList<>(body.statements());
        BoundExpression loweredValue = null;
        if (value != null && Completion.endsNormally(statements)) {
            loweredValue = lowerBlockValue(value);
            if (!completes(loweredValue)) {
                statements.add(asStatement(loweredValue, loweredValue.span()));
                loweredValue = null;
            }
        }
        var releases = releasesAfterValue(body, block.span());
        if (loweredValue != null && !releases.isEmpty()) {
            var span = loweredValue.span();
            if (!(loweredValue instanceof BoundExpression.Literal)) {
                var local = new LocalVariable("value", loweredValue.type(), LocalKind.HIDDEN, span);
                statements.add(new BoundStatement.VariableDeclaration(local, loweredValue, span));
                loweredValue = new BoundExpression.LocalRead(local, span);
            }
            statements.addAll(releases);
        }
        var completesNormally = block.completesNormally() && Completion.endsNormally(statements);
        return new BoundBlock(statements, loweredValue, completesNormally, block.span());
    }

    /// Lowers the value of a block, in an operation frame of its own: a value of a collection type, the value of a
    /// function's body, is owned and moved out of its counted local, as `return` moves it.
    private BoundExpression lowerBlockValue(BoundExpression value) {
        var frame = frames.open(value.span());
        var lowered = value.type() instanceof CountedType ? collections.movedOut(value) : lowerExpression(value);
        return frames.close(frame, lowered);
    }

    /// Lowers an expression of a scalar or a collection type; [ScalarExpansion] lowers those of compound types where
    /// they are used, and [CollectionLowering] those on collections.
    BoundExpression lowerExpression(BoundExpression expression) {
        if (CollectionLowering.handles(expression)) {
            return collections.lower(expression);
        }
        return lowerOrdinary(expression);
    }

    /// Lowers an expression that is not one that [CollectionLowering] handles, or that it hands back.
    BoundExpression lowerOrdinary(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Operation operation -> lowerOperation(operation);
            case BoundExpression.Invocation invocation -> lowerFramedInvocation(invocation);
            case BoundExpression.ControlValue control -> lowerControlValue(control);
            case BoundExpression.Compound compound -> expansion.lowerScalarValue(compound);
            case BoundExpression.JavaFieldRead read -> lowerJavaFieldRead(read);
            case BoundExpression.LocalRead read
            when Aliases.isAliasRead(read) ->
                collections.aliases().readsOf(read).getFirst();
            case BoundExpression.Leaf _ -> expression;
            case BoundExpression.Lowered lowered -> throw notLowered(lowered);
            case BoundExpression.CollectionExpression collection -> throw notLowered(collection);
            // A lambda is a value of a function type, which [CollectionLowering] lowers.
            case BoundExpression.Lambda lambda -> throw notLowered(lambda);
        };
    }

    /// Lowers `javaValue`, a Java call, a construction, a field read or a host function call, into the statements to
    /// run first, which build the records it takes (milestone 4 design 8.2), and the lowered call or read, the one
    /// scalar of the expansion; or into statements that cannot complete normally, when one of its operands cannot.
    Expansion lowerJavaValue(BoundExpression javaValue) {
        if (takesRecord(javaValue)) {
            return expansion.expandRecordArguments(javaValue);
        }
        var lowered = lowerExpression(javaValue);
        return completes(lowered)
                ? Expansion.of(List.of(lowered))
                : Expansion.never(List.of(asStatement(lowered, javaValue.span())));
    }

    /// Returns whether `javaValue` is a Java call, a construction or a host function call that takes a record
    /// declared or mapped as a struct, which lowering builds before the call.
    private static boolean takesRecord(BoundExpression javaValue) {
        return switch (javaValue) {
            case BoundExpression.JavaCall call -> ScalarExpansion.takesRecord(call.method());
            case BoundExpression.JavaNew construction -> ScalarExpansion.takesRecord(construction.constructor());
            case BoundExpression.HostFunctionCall call -> ScalarExpansion.takesRecord(call.signature());
            default -> false;
        };
    }

    /// Lowers a Java call: its receiver, if any, then its arguments, the records it takes built first.
    private BoundExpression lowerJavaCall(BoundExpression.JavaCall call) {
        if (takesRecord(call)) {
            return expansion.expandRecordArguments(call).scalarValue(call.type(), call.span());
        }
        return lowerOperands(call);
    }

    /// Lowers a Java construction: its arguments, the records it takes built first.
    private BoundExpression lowerJavaNew(BoundExpression.JavaNew construction) {
        if (takesRecord(construction)) {
            return expansion.expandRecordArguments(construction).scalarValue(construction.type(), construction.span());
        }
        return lowerOperands(construction);
    }

    /// Lowers a Java field read: its receiver, if any.
    private BoundExpression lowerJavaFieldRead(BoundExpression.JavaFieldRead read) {
        var receiver = read.receiver();
        if (receiver == null) {
            return read;
        }
        return lowerOperands(read);
    }

    private BoundExpression lowerOperation(BoundExpression.Operation operation) {
        return switch (operation) {
            case BoundExpression.Unary _, BoundExpression.JavaWidening _ -> lowerOperands(operation);
            case BoundExpression.Binary binary -> lowerBinary(binary);
            case BoundExpression.Conversion conversion -> lowerConversion(conversion);
            case BoundExpression.JavaCallback callback -> lowerCallback(callback);
            case BoundExpression.Interpolation interpolation -> lowerInterpolation(interpolation);
        };
    }

    /// Lowers the conversion of a function value passed to Java (milestone 6 design 5.2) in an operation frame of
    /// its own: the conversion borrows the value, so an owned one, such as a new lambda's value, is released
    /// once Java has its frozen copy (R4). The conversion runs no script code.
    private BoundExpression lowerCallback(BoundExpression.JavaCallback callback) {
        var frame = frames.openOperation(List.of(callback.function()), false, callback.span());
        return frames.close(frame, lowerOperands(callback));
    }

    private BoundExpression lowerBinary(BoundExpression.Binary binary) {
        var left = lowerExpression(binary.left());
        var right = lowerExpression(binary.right());
        if (ExpressionCompletion.isShortCircuit(binary)) {
            return Completion.shortCircuit(binary, left, right);
        }
        return orNever(
                new BoundExpression.Binary(
                        binary.operator(), left, right, binary.type(), binary.operatorSpan(), binary.span()),
                List.of(left, right));
    }

    /// Lowers `invocation` in an operation frame of its own when it takes collections, so that the owned values it
    /// takes are released, and its protections undone, once it returns (milestone 5 design 2.3, R3 and R4). A
    /// subscription runs no script code (milestone 6 design 9.3): its frame only releases an owned handler, such
    /// as a new lambda's value, once the registry retained it (F9).
    private BoundExpression lowerFramedInvocation(BoundExpression.Invocation invocation) {
        var direct = invocation instanceof BoundExpression.ValueCall call ? lambdas.directCall(call) : null;
        if (direct != null) {
            return lowerOrdinary(direct);
        }
        var operands = Operands.of(invocation);
        if (!collections.anyCollection(operands)) {
            return lowerInvocation(invocation);
        }
        var runsScriptCode = !(invocation instanceof BoundExpression.SubscriptionCall);
        var frame = frames.openOperation(operands, runsScriptCode, invocation.span());
        return frames.close(frame, lowerInvocation(invocation));
    }

    private BoundExpression lowerInvocation(BoundExpression.Invocation invocation) {
        return switch (invocation) {
            case BoundExpression.Call call when ScalarExpansion.takesCompoundValues(call) -> expansion.lowerCall(call);
            // The result a join delivers has no operands (milestone 10 design 4.6).
            case BoundExpression.Print _,
                    BoundExpression.Call _,
                    BoundExpression.BuiltinCall _,
                    BoundExpression.JoinResult _ -> lowerOperands(invocation);
            case BoundExpression.ValueCall call -> expansion.lowerValueCall(call);
            case BoundExpression.HostFunctionCall call -> lowerHostFunctionCall(call);
            // A subscription or a cancellation (milestone 6 design 9.3) takes its operand as it is, and so does a
            // member of a coroutine's handle (milestone 10 design 2.5).
            case BoundExpression.SubscriptionCall _, BoundExpression.CoroutineCall _ -> lowerOperands(invocation);
            case BoundExpression.Start start -> lowerStart(start);
            case BoundExpression.JavaNew construction -> lowerJavaNew(construction);
            case BoundExpression.JavaCall call -> lowerJavaCall(call);
            case BoundExpression.OperatorCall call -> expansion.lowerOperatorCall(call);
            case BoundExpression.UnaryOperatorCall call -> lowerInvocation(ScalarExpansion.callOf(call));
        };
    }

    /// Lowers the start of a coroutine (milestone 10 design 4.1): its arguments, each compound one taken apart.
    private BoundExpression lowerStart(BoundExpression.Start start) {
        return ScalarExpansion.takesCompoundParameters(start.function())
                ? expansion.lowerStart(start)
                : lowerOperands(start);
    }

    /// Lowers a call of a host function: its arguments, the records it takes built first (milestone 4 design 8.2).
    private BoundExpression lowerHostFunctionCall(BoundExpression.HostFunctionCall call) {
        if (takesRecord(call)) {
            return expansion.expandRecordArguments(call).scalarValue(call.type(), call.span());
        }
        return lowerOperands(call);
    }

    /// A conversion of a value to its own type does nothing and disappears.
    private BoundExpression lowerConversion(BoundExpression.Conversion conversion) {
        var operand = lowerExpression(conversion.operand());
        return operand.type() == conversion.target()
                ? operand
                : orNever(
                        new BoundExpression.Conversion(conversion.target(), operand, conversion.span()),
                        List.of(operand));
    }

    /// An interpolation becomes the texts to join, its non-empty pieces and the text form of each part, joined by
    /// `Strings.interpolate` when there are two or more (design 6.5).
    private BoundExpression lowerInterpolation(BoundExpression.Interpolation interpolation) {
        var span = interpolation.span();
        var parts = new ArrayList<BoundExpression>();
        for (var part : interpolation.parts()) {
            var lowered = lowerExpression(part);
            parts.add(lowered);
            if (!completes(lowered)) {
                return sequence(parts, BuiltinType.STRING, span);
            }
        }
        return joinedTexts(interpolation.pieces(), parts, span);
    }

    /// Returns the text of an interpolation whose pieces are `pieces` and whose lowered parts, which complete
    /// normally, are `parts`: its non-empty pieces and the text form of each part, joined by `Strings.interpolate`
    /// when there are two or more.
    static BoundExpression joinedTexts(List<String> pieces, List<BoundExpression> parts, SourceSpan span) {
        var texts = new ArrayList<BoundExpression>();
        addPiece(texts, pieces.getFirst(), span);
        for (var index = 0; index < parts.size(); index++) {
            var part = parts.get(index);
            texts.add(
                    part.type() == BuiltinType.STRING
                            ? part
                            : new BoundExpression.Conversion(BuiltinType.STRING, part, part.span()));
            addPiece(texts, pieces.get(index + 1), span);
        }
        return texts.size() == 1
                ? texts.getFirst()
                : new BoundExpression.BuiltinCall(BuiltinTable.interpolation(texts.size()), texts, span);
    }

    private static void addPiece(List<BoundExpression> texts, String piece, SourceSpan span) {
        if (!piece.isEmpty()) {
            texts.add(new BoundExpression.StringLiteral(piece, span));
        }
    }

    /// Lowers the operands of `expression`, an operation, in emission order, and rebuilds it around them.
    private BoundExpression lowerOperands(BoundExpression expression) {
        var operands = lowerAll(EmissionOperands.of(expression));
        return orNever(EmissionOperands.with(expression, operands), operands);
    }

    private List<BoundExpression> lowerAll(List<BoundExpression> expressions) {
        var lowered = new ArrayList<BoundExpression>();
        for (var expression : expressions) {
            lowered.add(lowerExpression(expression));
        }
        return lowered;
    }

    private BoundExpression lowerControlValue(BoundExpression.ControlValue control) {
        return switch (control) {
            case BoundExpression.BlockValue block ->
                new BoundExpression.BlockValue(lowerBlock(block.block()), block.type());
            case BoundExpression.IfValue ifValue ->
                MatchLowering.hasPatternMatch(ifValue.arms())
                        ? scalarValueOf(expansion.matches().expandIfValue(ifValue), ifValue.type(), ifValue.span())
                        : lowerIfValue(ifValue);
            case BoundExpression.MatchValue match ->
                scalarValueOf(expansion.matches().expandValue(match), match.type(), match.span());
        };
    }

    /// Lowers an `if` value; a condition that cannot complete normally ends it, as in an `if` statement.
    private BoundExpression lowerIfValue(BoundExpression.IfValue ifValue) {
        var arms = lowerArms(ifValue.arms());
        var elseBlock = lowerBlock(ifValue.elseBlock());
        var cut = firstConditionThatCannotComplete(arms);
        if (cut == 0) {
            return sequence(List.of(arms.getFirst().condition().head()), ifValue.type(), ifValue.span());
        }
        if (cut > 0) {
            elseBlock = conditionAsElse(arms.get(cut));
            arms = arms.subList(0, cut);
        }
        return new BoundExpression.IfValue(arms, elseBlock, ifValue.type(), ifValue.span());
    }

    /// Returns `value`, a value of a scalar type, `()` or `never` taken apart, as one expression: a value block of its
    /// prelude and its scalar, if any.
    private static BoundExpression scalarValueOf(Expansion value, Type type, SourceSpan span) {
        if (value.completes() && value.scalars().isEmpty()) {
            return new BoundExpression.BlockValue(new BoundBlock(value.prelude(), null, true, span), type);
        }
        return value.scalarValue(type, span);
    }

    /// Returns the error for a node that lowering does not handle: one that only lowering produces.
    private static IllegalStateException notLowered(Object node) {
        return new IllegalStateException("not lowered: " + node);
    }

    /// The lowered statements of a block, and the counted locals to release after its value.
    record LoweredBody(List<BoundStatement> statements, List<LocalVariable> afterValue) {

        LoweredBody {
            statements = List.copyOf(statements);
            afterValue = List.copyOf(afterValue);
        }
    }
}
