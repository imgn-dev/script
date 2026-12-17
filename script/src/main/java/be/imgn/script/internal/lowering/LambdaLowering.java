package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LambdaForm;
import be.imgn.script.internal.semantics.LambdaForms;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Lowers lambdas (milestone 6 design 2.1, 2.2, F4, F6, F11): each lambda's body becomes a function of the
/// module, whose method takes the function value first and whose prologue copies each capture into a local; and
/// each lambda that captures becomes the creation of a function value from its captures, on the heap or, for a
/// scoped one, from the VM's arena. A direct lambda's body instead becomes a function taking its captures, then
/// its parameters, and its calls become calls of that function.
///
/// A capture is laid out as its scalars, in the order of the captures, which is the order of their first
/// mention: each scalar takes the next entry of the array of its kind (`int`, `float` or reference), and a
/// counted one is a counted reference capture.
final class LambdaLowering {

    /// The name of the hidden first parameter of a lambda's method, the function value called.
    private static final String VALUE_NAME = "function";

    /// The name of the hidden local holding a scoped value while its captures are written.
    private static final String SCOPED_NAME = "scoped";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final Layouts layouts;

    /// The function value of the lambda whose body is being lowered under the borrow checker, or `null`.
    private @Nullable LocalVariable checkedValue;

    /// The reference capture of each counted capture scalar of the lambda whose body is being lowered under the
    /// borrow checker.
    private final IdentityHashMap<LocalVariable, Integer> countedCaptures = new IdentityHashMap<>();

    /// The method of each direct lambda, as a function of the module taking the captures, then the parameters.
    /// Only looked up, never iterated.
    private final IdentityHashMap<LambdaSymbol, FunctionSymbol> directSymbols = new IdentityHashMap<>();

    /// The direct lambda each `let` local lowered so far is bound to, with what its calls pass for the captures.
    /// Only looked up, never iterated.
    private final IdentityHashMap<LocalVariable, DirectLocal> directLocals = new IdentityHashMap<>();

    LambdaLowering(Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.layouts = expansion.layouts();
    }

    /// Returns the function the body of `lambda` compiles to: named as its method, taking the function value, then
    /// the scalars of its parameters; its body starts by copying each capture scalar from the value into the local
    /// the body reads (design 2.1). The captures are borrowed bindings, which the value covers for the call (F6).
    BoundFunction lift(LambdaSymbol lambda) {
        if (lambda.form() == LambdaForm.DIRECT) {
            return liftDirect(lambda);
        }
        var span = lambda.span();
        var type = lambda.type();
        var value = new LocalVariable(VALUE_NAME, type, LocalKind.HIDDEN, span);
        var parameterTypes = new ArrayList<Type>();
        parameterTypes.add(type);
        parameterTypes.addAll(type.parameterTypes());
        var symbol = new FunctionSymbol(
                lambda.methodName(),
                parameterTypes,
                type.resultType(),
                false,
                true,
                lambda.signature().nameSpan());
        var parameters = new ArrayList<LocalVariable>();
        parameters.add(value);
        parameters.addAll(expansion.parameters(lambda.parameters()));
        var prologue = new ArrayList<BoundStatement>();
        var captures = captureScalars(lambda);
        for (var capture : captures) {
            var read = new BoundExpression.CaptureRead(
                    RuntimeCalls.read(value, span),
                    capture.kind(),
                    capture.index(),
                    capture.local().type(),
                    span);
            prologue.add(new BoundStatement.VariableDeclaration(capture.local(), read, span));
            if (capture.counted() && lowerer.settings().borrowChecks()) {
                countedCaptures.put(capture.local(), capture.index());
            }
        }
        checkedValue = lowerer.settings().borrowChecks() ? value : null;
        try {
            return new BoundFunction(symbol, parameters, lowerBody(lambda, prologue));
        } finally {
            checkedValue = null;
            countedCaptures.clear();
        }
    }

    /// Returns the function the body of `lambda`, a direct lambda, compiles to (design 2.2): named as its
    /// method, taking the scalars of its captures, then those of its parameters. The captures are borrowed
    /// bindings, which the caller holds for the call: its snapshot locals, or its own parameters and captures.
    private BoundFunction liftDirect(LambdaSymbol lambda) {
        var captureVariables = new ArrayList<LocalVariable>();
        for (var capture : lambda.captures()) {
            captureVariables.add(capture.variable());
        }
        var parameters = new ArrayList<>(expansion.parameters(captureVariables));
        parameters.addAll(expansion.parameters(lambda.parameters()));
        return new BoundFunction(directSymbol(lambda), parameters, lowerBody(lambda, List.of()));
    }

    /// Returns the lowered body of `lambda`, after `prologue`, spilled.
    private BoundBlock lowerBody(LambdaSymbol lambda, List<BoundStatement> prologue) {
        var collections = lowerer.collections();
        collections.enterBody(collections.handlesCollections(lambda.body()));
        try {
            var body = lowerer.lowerBlock(lambda.body());
            var statements = new ArrayList<>(prologue);
            statements.addAll(body.statements());
            var withPrologue = new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
            return Spiller.lowerBlock(withPrologue);
        } finally {
            collections.exitBody();
        }
    }

    /// Returns the symbol of the method of `lambda`, a direct lambda (design 2.2): a function of the module
    /// named as the lambda's method, whose parameters are its captures, then its own parameters.
    private FunctionSymbol directSymbol(LambdaSymbol lambda) {
        var known = directSymbols.get(lambda);
        if (known != null) {
            return known;
        }
        var parameterTypes = new ArrayList<Type>();
        for (var capture : lambda.captures()) {
            parameterTypes.add(capture.variable().type());
        }
        var type = lambda.type();
        parameterTypes.addAll(type.parameterTypes());
        var symbol = new FunctionSymbol(
                lambda.methodName(),
                parameterTypes,
                type.resultType(),
                false,
                true,
                lambda.signature().nameSpan());
        directSymbols.put(lambda, symbol);
        return symbol;
    }

    /// Returns the statements `declaration` becomes if it binds a `let` local to a direct lambda (design 2.2),
    /// or `null` otherwise: the lambda's captures evaluated where it stands, each into a snapshot local, which
    /// the calls pass, owned (retained if borrowed, which copies a pinned storage, R1) and released at the
    /// local's last mention (R5). A capture of a parameter or of a capture of the enclosing body, which nothing
    /// changes and the caller covers for the whole body, is read at each call instead: a scoped parameter so
    /// captured is held borrowed, not copied (F11 rule 6).
    @Nullable
    List<BoundStatement> declareDirect(BoundStatement.VariableDeclaration declaration) {
        var lambda = LambdaForms.literalOf(declaration.initializer());
        if (lambda == null || lambda.form() != LambdaForm.DIRECT) {
            return null;
        }
        var local = declaration.variable();
        var snapshots = snapshotsOf(declaration.initializer(), local.name() + "$");
        var statements = new ArrayList<BoundStatement>();
        for (var snapshot : snapshots.declarations()) {
            statements.addAll(lowerer.lowerOne(snapshot));
        }
        directLocals.put(local, new DirectLocal(lambda, snapshots.capturedLocals(), snapshots.locals()));
        return statements;
    }

    /// Returns the call of a direct lambda that `call` makes, as a call of a function of the module, or `null` if
    /// its callee is no direct lambda: for a `let` local bound to one, the call of its method with the locals its
    /// declaration captured, then the arguments; for a lambda called where it is written, a block that first
    /// evaluates its captures into snapshot locals, released after the call (R5), then calls it (design 2.2).
    @Nullable
    BoundExpression directCall(BoundExpression.ValueCall call) {
        var span = call.span();
        if (call.callee() instanceof BoundExpression.LocalRead read) {
            var direct = directLocals.get(read.variable());
            return direct == null ? null : callOf(direct.lambda(), direct.capturedLocals(), call.arguments(), span);
        }
        var lambda = LambdaForms.literalOf(call.callee());
        if (lambda == null || lambda.form() != LambdaForm.DIRECT) {
            return null;
        }
        var snapshots = snapshotsOf(call.callee(), "");
        var value = callOf(lambda, snapshots.capturedLocals(), call.arguments(), span);
        var block = new BoundBlock(snapshots.declarations(), value, true, span);
        return new BoundExpression.BlockValue(block, call.type());
    }

    /// Returns the snapshot locals of the captures of `local` if it is a `let` local bound to a direct lambda,
    /// declared with it: what lives as long as it does (milestone 10 design 4.2); `null` for any other local.
    @Nullable
    List<LocalVariable> snapshotsOfDirect(LocalVariable local) {
        var direct = directLocals.get(local);
        return direct == null ? null : direct.snapshots();
    }

    /// Returns the releases of what `local`, a `let` local bound to a direct lambda, holds, at the end of its use
    /// on the line of `span` (R5): its snapshot locals; `null` if `local` is not such a local.
    @Nullable
    List<BoundStatement> releasesOfDirect(LocalVariable local, SourceSpan span) {
        var direct = directLocals.get(local);
        if (direct == null) {
            return null;
        }
        var releases = new ArrayList<BoundStatement>();
        for (var snapshot : direct.snapshots()) {
            releases.addAll(lowerer.ownership().releasesOf(snapshot, span));
        }
        return releases;
    }

    /// Returns the call of the method of `lambda`, a direct lambda, with the reads of `capturedLocals`, then
    /// `arguments`.
    private BoundExpression.Call callOf(
            LambdaSymbol lambda, List<LocalVariable> capturedLocals, List<BoundExpression> arguments, SourceSpan span) {
        var operands = new ArrayList<BoundExpression>();
        for (var captured : capturedLocals) {
            operands.add(new BoundExpression.LocalRead(captured, span));
        }
        operands.addAll(arguments);
        return new BoundExpression.Call(directSymbol(lambda), operands, span);
    }

    /// Returns the snapshots of the captures of the direct lambda written as `literal`: a `let` local
    /// named after the capture, after `prefix`, declared with the capture's read, for each capture but those of
    /// parameters and of captures of the enclosing body, which are passed as they are.
    private static Snapshots snapshotsOf(BoundExpression literal, String prefix) {
        var declarations = new ArrayList<BoundStatement>();
        var capturedLocals = new ArrayList<LocalVariable>();
        var locals = new ArrayList<LocalVariable>();
        var sources =
                literal instanceof BoundExpression.Lambda written ? written.captures() : List.<BoundExpression>of();
        for (var source : sources) {
            var read = (BoundExpression.LocalRead) source;
            var variable = read.variable();
            if (variable.kind() == LocalKind.PARAMETER || variable.kind() == LocalKind.CAPTURE) {
                capturedLocals.add(variable);
                continue;
            }
            var snapshot = new LocalVariable(prefix + variable.name(), variable.type(), LocalKind.LET, read.span());
            declarations.add(new BoundStatement.VariableDeclaration(snapshot, read, read.span()));
            capturedLocals.add(snapshot);
            locals.add(snapshot);
        }
        return new Snapshots(declarations, capturedLocals, locals);
    }

    /// Returns the value of `lambda`, a lambda that captures, as a construction (design F4): each capture read in
    /// order, a counted one owned (retained if borrowed, which copies a pinned storage, R1), in a frame of its own;
    /// then a new value of the lambda's slot, held by a counted local; then each capture scalar written into it, a
    /// counted one moved; then, under the borrow checker, the versions of what it captures recorded (plan
    /// refinement 10). The frame's end releases the owned captures that a trap left behind (R4).
    CollectionLowering.Value create(BoundExpression.Lambda lambda) {
        if (lambda.lambda().form() == LambdaForm.SCOPED) {
            return scoped(lambda);
        }
        var span = lambda.span();
        var type = lambda.type();
        var owner = frames.ownedTemp(type, span);
        var frame = frames.open(span);
        var statements = new ArrayList<BoundStatement>();
        var reads = new ArrayList<BoundExpression>();
        for (var source : lambda.captures()) {
            var scalars = lowerer.collections().evaluatedScalars(source, statements);
            if (scalars == null) {
                return CollectionLowering.Value.never(frames.closeStatements(frame, statements), type);
            }
            reads.addAll(scalars);
        }
        var captures = captureScalars(lambda.lambda());
        statements.add(new BoundStatement.Assignment(
                owner, new BoundExpression.NewFunctionValue(lambda.lambda(), shapeOf(captures), false, span), span));
        var value = RuntimeCalls.read(owner, span);
        addInitialisation(statements, value, captures, reads, span);
        for (var read : reads) {
            var moved = CompoundOwnership.ownerOf(read);
            if (moved != null) {
                statements.add(RuntimeCalls.clear(moved, span));
            }
        }
        addCaptureRecord(statements, value, span);
        return CollectionLowering.Value.owned(frames.closeStatements(frame, statements), owner, span);
    }

    /// Returns the value of `lambda`, a scoped lambda (design F11 rules 2 and 3): each capture read where the
    /// lambda stands, as an operand of the call it is an argument of, borrowed (protected or checked as that
    /// call's operation decided, R3), except an alias's element, copied into owned locals of the call's frame
    /// (R1, R4); then the arena's next object, pushed on the pin stack, which the call's frame unwinds once
    /// its register reads are done; then each capture scalar written into it, uncounted; then, under the borrow
    /// checker, the versions of what it captures recorded. The value is borrowed: nothing releases it.
    private CollectionLowering.Value scoped(BoundExpression.Lambda lambda) {
        var span = lambda.span();
        var type = lambda.type();
        var collections = lowerer.collections();
        var statements = new ArrayList<BoundStatement>();
        var reads = new ArrayList<BoundExpression>();
        for (var source : lambda.captures()) {
            var aliasRead = source instanceof BoundExpression.LocalRead read && Aliases.isAliasRead(read);
            var scalars = aliasRead
                    ? collections.evaluatedScalars(source, statements)
                    : collections.borrowedScalars(source, statements);
            if (scalars == null) {
                return CollectionLowering.Value.never(statements, type);
            }
            reads.addAll(scalars);
        }
        var captures = captureScalars(lambda.lambda());
        var scoped = new LocalVariable(SCOPED_NAME, type, LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(
                scoped, new BoundExpression.NewFunctionValue(lambda.lambda(), shapeOf(captures), true, span), span));
        frames.unwindAtEnd();
        var value = RuntimeCalls.read(scoped, span);
        addInitialisation(statements, value, captures, reads, span);
        addCaptureRecord(statements, value, span);
        return new CollectionLowering.Value(
                statements, RuntimeCalls.read(scoped, span), null, true, Protections.Source.STABLE, type);
    }

    /// Adds to `statements` the writes of `reads`, the scalars of `captures` in order, into the new function value
    /// `value` reads.
    private static void addInitialisation(
            List<BoundStatement> statements,
            BoundExpression value,
            List<CaptureScalar> captures,
            List<BoundExpression> reads,
            SourceSpan span) {
        for (var position = 0; position < captures.size(); position++) {
            var capture = captures.get(position);
            var index = RuntimeCalls.integer(capture.index(), span);
            statements.add(RuntimeCalls.statement(RuntimeCalls.call(
                    initializerOf(capture.kind()), BuiltinType.UNIT, span, value, index, reads.get(position))));
        }
    }

    /// Adds to `statements`, under the borrow checker, its record of the versions of what the new function value
    /// `value` reads captures (plan refinement 10).
    private void addCaptureRecord(List<BoundStatement> statements, BoundExpression value, SourceSpan span) {
        if (lowerer.settings().borrowChecks()) {
            statements.add(RuntimeCalls.statement(
                    RuntimeCalls.call(CompilerRuntime.BORROW_CHECKS_RECORD_CAPTURES, BuiltinType.UNIT, span, value)));
        }
    }

    /// Returns the borrow checker's check of the read at `span` of `local`, if it is a counted capture scalar of
    /// the lambda whose body is being lowered under the borrow checker (plan refinement 10); `null` otherwise.
    @Nullable
    BoundStatement captureCheck(LocalVariable local, SourceSpan span) {
        var capture = countedCaptures.get(local);
        var value = checkedValue;
        if (capture == null || value == null) {
            return null;
        }
        return RuntimeCalls.statement(RuntimeCalls.call(
                CompilerRuntime.BORROW_CHECKS_CHECK_CAPTURE,
                BuiltinType.UNIT,
                span,
                RuntimeCalls.read(value, span),
                RuntimeCalls.integer(capture, span),
                RuntimeCalls.integer(frames.lineOf(span), span)));
    }

    /// Returns `read`, the read of a scalar local, preceded by the borrow checker's check if it is a counted
    /// capture scalar ([#captureCheck]).
    BoundExpression checked(BoundExpression read) {
        if (!(read instanceof BoundExpression.LocalRead local)) {
            return read;
        }
        var check = captureCheck(local.variable(), read.span());
        if (check == null) {
            return read;
        }
        return new BoundExpression.BlockValue(new BoundBlock(List.of(check), read, true, read.span()), read.type());
    }

    /// Returns the scalars of the captures of `lambda`, in layout order, each with the local the body reads and
    /// its entry in the array of its kind.
    private List<CaptureScalar> captureScalars(LambdaSymbol lambda) {
        var scalars = new ArrayList<CaptureScalar>();
        var counts = new EnumMap<ScalarKind, Integer>(ScalarKind.class);
        for (var capture : lambda.captures()) {
            var variable = capture.variable();
            var layoutScalars = layouts.layoutOf(variable.type()).scalars();
            var locals = Layouts.isCompound(variable.type()) ? expansion.scalarsOf(variable) : List.of(variable);
            for (var position = 0; position < layoutScalars.size(); position++) {
                var scalar = layoutScalars.get(position);
                var kind = scalar.kind();
                var index = counts.getOrDefault(kind, 0);
                counts.put(kind, index + 1);
                scalars.add(new CaptureScalar(locals.get(position), kind, index, scalar.type() instanceof CountedType));
            }
        }
        return scalars;
    }

    /// Returns the capture layout `scalars` make: each kind's names in order, and the counted reference captures.
    private static CaptureShape shapeOf(List<CaptureScalar> scalars) {
        var intNames = new ArrayList<String>();
        var floatNames = new ArrayList<String>();
        var longNames = new ArrayList<String>();
        var referenceNames = new ArrayList<String>();
        var counted = new ArrayList<Integer>();
        for (var scalar : scalars) {
            var names = switch (scalar.kind()) {
                case INT -> intNames;
                case FLOAT -> floatNames;
                case LONG -> longNames;
                case REFERENCE -> referenceNames;
            };
            if (scalar.counted()) {
                counted.add(referenceNames.size());
            }
            names.add(scalar.local().name());
        }
        return new CaptureShape(intNames, floatNames, longNames, referenceNames, counted);
    }

    private static RuntimeMember initializerOf(ScalarKind kind) {
        return switch (kind) {
            case INT -> CompilerRuntime.FUNCTION_VALUE_INIT_INT;
            case FLOAT -> CompilerRuntime.FUNCTION_VALUE_INIT_FLOAT;
            case LONG -> CompilerRuntime.FUNCTION_VALUE_INIT_LONG;
            case REFERENCE -> CompilerRuntime.FUNCTION_VALUE_INIT_REFERENCE;
        };
    }

    /// A direct lambda a `let` local is bound to, the locals each call passes for its captures, in order, and
    /// the snapshot locals among them, which the local's last mention releases.
    private record DirectLocal(
            LambdaSymbol lambda, List<LocalVariable> capturedLocals, List<LocalVariable> snapshots) {}

    /// The snapshots of a direct lambda's captures: the declarations of the snapshot locals, the locals the calls
    /// pass for the captures, in order, and the snapshot locals among them.
    private record Snapshots(
            List<BoundStatement> declarations, List<LocalVariable> capturedLocals, List<LocalVariable> locals) {}

    /// A scalar of a capture: the local the lambda's body reads, its kind, its entry in its kind's array, and
    /// whether it is counted.
    private record CaptureScalar(LocalVariable local, ScalarKind kind, int index, boolean counted) {}
}
