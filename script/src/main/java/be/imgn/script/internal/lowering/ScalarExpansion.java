package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;
import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.JavaValueType;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.JavaTypes;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.Operands;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Takes the values of compound types apart into their scalars (milestone 4 design 7.5, rules 1 to 5), for the
/// [Lowerer]: after it, the tree holds only scalar values.
///
/// - A compound local becomes one local per scalar of its layout, named `name$path` (`p$x`, `hero$position$x`), with
///   the local's kind and span, so a hidden local stays hidden; a compound parameter likewise.
/// - A compound expression becomes an [Expansion]: a read of a local, the reads of its scalar locals; a construction,
///   its initialisers in layout order, those that are not pure first stored in hidden locals, in written order,
///   when the written order differs from the layout order (rule 3), and for a variant, its tag and the neutral value
///   of every slot it does not use (design 7.1); a field read, the slice of its target's scalars; a struct or sum type
///   constant, a literal per scalar (design 1.8).
/// - An operation on compound operands, a call or an equality, gathers their scalars with [ScalarOperands] (rule 1),
///   in a value block where the operation stood when operands need hidden locals.
/// - Equality becomes the comparisons of the scalars, combined with an eager `&`, negated for `!=` (rule 5): for a
///   sum type, the tags', then those of the variant's slots, chosen by a [BoundExpression.SwitchValue] ([ScalarPairs]).
/// - Storing a whole value becomes a [BoundStatement.ScalarAssignment] (rule 4), or declarations of the scalar
///   locals for a `let`, whose locals no initialiser can read.
/// - A compound module variable becomes one scalar module variable per scalar, each in a cell of its own
///   ([ModuleVariableScalars], design 7.6); its initialiser becomes a function of its own, `$init$name`, which
///   returns the value as a function does.
/// - A compound value crosses a return through the return registers ([RegisterTransfers], rule 6).
/// - A block or an `if` whose value is compound assigns it to result locals ([ResultLocals], rule 7).
/// - A `match`, and an `if` with an `if let` condition that a decision tree tests, become a lowered match
///   ([MatchLowering], design 7.7), whose value, compound or not, is in result locals.
/// - A Java call that maps exceptions to results is materialised into the scalars of its `Result`
///   ([ResultMaterialisation], design 7.8).
/// - A record that a Java call, a Java field read or a host function call gives is read component by component, and
///   a struct that goes to a Java or host function parameter or a Java field of a record type is built into a
///   record ([RecordLowering], design 8.2).
/// - An operation of the built-in structs (`v + w`, `-v`, `v.dot(w)`, their text form) is expanded inline into `f32`
///   operations, and `v.normalized()` calls a support method that returns the value through the return registers
///   ([VectorLowering], design 7.9).
/// - A call of `s.indexOf(t)`, `i32.parse(s)` or `f32.parse(s)`, whose value is an `Option`, gives its scalars after
///   the call ([OptionCallLowering], design 3.6).
final class ScalarExpansion {

    /// Joins a local's name and a scalar's path in the name of a scalar local, as the JVM forbids `.` in local names.
    private static final String PATH_SEPARATOR = "$";

    private final Layouts layouts;
    private final Lowerer lowerer;
    private final ModuleVariableScalars moduleVariables;
    private final GlobalVariableScalars globalVariables;
    private final ResultLocals resultLocals;
    private final MatchLowering matches;
    private final RecordLowering records;
    private final ResultMaterialisation materialisation;
    private final VectorLowering vectors;
    private final OptionCallLowering optionCalls;

    /// The initialiser functions of the compound module variables lowered so far, in declaration order.
    private final List<BoundFunction> initializers = new ArrayList<>();

    /// The scalar locals of each compound local, made at its first use. Only looked up, never iterated.
    private final Map<LocalVariable, List<LocalVariable>> scalarLocals = new HashMap<>();

    ScalarExpansion(Layouts layouts, Lowerer lowerer, PatternResults patterns) {
        this.layouts = layouts;
        this.lowerer = lowerer;
        this.moduleVariables = new ModuleVariableScalars(layouts);
        this.globalVariables = new GlobalVariableScalars(layouts);
        this.resultLocals = new ResultLocals(this, lowerer, layouts);
        this.matches = new MatchLowering(lowerer, this, resultLocals, layouts, patterns);
        this.records = new RecordLowering(lowerer, this, resultLocals, layouts);
        this.materialisation = new ResultMaterialisation(lowerer, this, records);
        this.vectors = new VectorLowering(this, layouts);
        this.optionCalls = new OptionCallLowering(this, layouts);
    }

    /// Returns the layouts of the compilation.
    Layouts layouts() {
        return layouts;
    }

    /// Returns the result locals of block, `if` and `match` values.
    ResultLocals resultLocals() {
        return resultLocals;
    }

    /// Returns the lowering of `match` and `if let` (milestone 4 design 7.7), which takes their compound values
    /// apart through this expansion.
    MatchLowering matches() {
        return matches;
    }

    /// Returns the lowering of the records that cross to and from Java (milestone 4 design 8.2), which a snippet
    /// returning a struct to the host also uses (design 8.3).
    RecordLowering records() {
        return records;
    }

    /// Returns the builder of the host bridges of exported functions (milestone 4 design 8.3), which reads and
    /// builds records as this expansion does.
    BridgeLowering bridges() {
        return new BridgeLowering(records, layouts);
    }

    /// Returns `parameters` with each one of a compound type replaced by its scalars, in layout order (design 7.3).
    List<LocalVariable> parameters(List<LocalVariable> parameters) {
        var scalars = new ArrayList<LocalVariable>();
        for (var parameter : parameters) {
            if (Layouts.isCompound(parameter.type())) {
                scalars.addAll(scalarsOf(parameter));
            } else {
                scalars.add(parameter);
            }
        }
        return scalars;
    }

    /// Returns whether `statement` stores, discards or returns a compound value, which [#lowerStatement] lowers.
    static boolean handles(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Store store ->
                Layouts.isCompound(store.variable().type());
            case BoundStatement.ModuleVariableStore store ->
                Layouts.isCompound(store.variable().type());
            case BoundStatement.GlobalVariableStore store ->
                Layouts.isCompound(store.signature().type());
            case BoundStatement.FieldStore _ -> true;
            case BoundStatement.ExpressionStatement discarded ->
                Layouts.isCompound(discarded.expression().type());
            case BoundStatement.Discard discard ->
                Layouts.isCompound(discard.value().type());
            case BoundStatement.Return returnStatement -> returnsCompoundValue(returnStatement);
            default -> false;
        };
    }

    /// Lowers `statement`, which [#handles] accepts, into scalar statements.
    List<BoundStatement> lowerStatement(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.VariableDeclaration declaration -> lowerDeclaration(declaration);
            case BoundStatement.Assignment assignment ->
                assignWhole(localPlaces(scalarsOf(assignment.variable())), assignment.value(), assignment.span());
            case BoundStatement.ModuleVariableDeclaration declaration -> lowerModuleVariableDeclaration(declaration);
            case BoundStatement.ModuleVariableAssignment assignment ->
                assignWhole(moduleVariables.placesOf(assignment.variable()), assignment.value(), assignment.span());
            case BoundStatement.GlobalVariableAssignment assignment ->
                assignWhole(
                        globalVariables.placesOf(assignment.path(), assignment.signature()),
                        assignment.value(),
                        assignment.span());
            case BoundStatement.FieldStore store -> lowerFieldStore(store);
            case BoundStatement.ExpressionStatement discarded ->
                expand(discarded.expression()).discarded();
            case BoundStatement.Discard discard -> discardWhole(discard.value());
            case BoundStatement.Return returnStatement -> lowerReturn(returnStatement);
            default -> throw new IllegalArgumentException("not a statement of a compound value: " + statement);
        };
    }

    /// Returns the initialiser functions of the compound module variables lowered so far, in declaration order.
    List<BoundFunction> initializers() {
        return List.copyOf(initializers);
    }

    /// Lowers `compound`, a field read, an equality or a vector operation whose value is a scalar, into a scalar
    /// expression.
    BoundExpression lowerScalarValue(BoundExpression.Compound compound) {
        return switch (compound) {
            case BoundExpression.FieldRead read
            when !Layouts.isCompound(read.type()) -> expandFieldRead(read).scalarValue(read.type(), read.span());
            case BoundExpression.CompoundEquality equality -> lowerEquality(equality);
            case BoundExpression.VectorOperation operation -> vectors.lowerScalar(operation);
            default -> throw notScalar(compound);
        };
    }

    /// Lowers a call of a function that takes compound parameters and returns a scalar: the call takes each one as its
    /// scalars (design 7.3), after rule 1.
    BoundExpression lowerCall(BoundExpression.Call call) {
        if (Layouts.isCompound(call.type())) {
            throw notScalar(call);
        }
        var arguments = expandArguments(call);
        if (!arguments.completes()) {
            return arguments.neverValue(call.type(), call.span());
        }
        return arguments.around(
                new BoundExpression.Call(call.function(), arguments.scalars(), call.span()), call.span());
    }

    /// Lowers the start of a coroutine (milestone 10 design 4.1) whose function takes compound parameters: each
    /// argument taken apart as a call's are (design 7.3), after rule 1.
    BoundExpression lowerStart(BoundExpression.Start start) {
        var operands = new ScalarOperands();
        var parameterTypes = start.function().parameterTypes();
        for (var index = 0; index < parameterTypes.size(); index++) {
            addOperand(operands, start.arguments().get(index), parameterTypes.get(index));
        }
        var arguments = operands.toExpansion();
        if (!arguments.completes()) {
            return arguments.neverValue(start.type(), start.span());
        }
        return arguments.around(
                new BoundExpression.Start(start.function(), arguments.scalars(), start.owned(), start.span()),
                start.span());
    }

    /// Lowers a call through a function value (milestone 6 design 2.3) whose result is a scalar: its callee,
    /// then its arguments, each compound one as its scalars, after rule 1. The operation frame that [Lowerer]
    /// opens for every invocation with a counted operand protects the callee as F6 says.
    BoundExpression lowerValueCall(BoundExpression.ValueCall call) {
        if (Layouts.isCompound(call.type())) {
            throw notScalar(call);
        }
        var operands = valueCallOperands(call);
        if (!operands.completes()) {
            return operands.neverValue(call.type(), call.span());
        }
        return operands.around(valueCallOf(call, operands.scalars()), call.span());
    }

    /// Lowers `call`, an operation that calls an operator definition (milestone 4 design 5) and gives a scalar: the
    /// call of the operator's function, its value negated when `negated`. When `swapped`, the call takes the
    /// operands as `(right, left)`: their scalars are first gathered in source order, each that is not pure stored
    /// in a hidden variable, so that the operands are still evaluated left to right.
    BoundExpression lowerOperatorCall(BoundExpression.OperatorCall call) {
        if (Layouts.isCompound(call.type())) {
            throw notScalar(call);
        }
        var called = call.swapped() ? lowerSwappedCall(call) : lowerer.lowerExpression(callOf(call));
        if (!call.negated() || !completes(called)) {
            return called;
        }
        return new BoundExpression.Unary(
                BoundUnaryOperator.BOOL_NOT, called, BuiltinType.BOOL, call.span(), call.span());
    }

    /// Returns the call of the operator's function that `call`, an operation that does not swap its operands,
    /// makes (milestone 4 design 5), whose value is the operation's unless it is negated.
    static BoundExpression.Call callOf(BoundExpression.OperatorCall call) {
        return new BoundExpression.Call(call.operator(), List.of(call.left(), call.right()), call.span());
    }

    /// Returns the call of the operator's function that `call`, an operation on one operand, makes.
    static BoundExpression.Call callOf(BoundExpression.UnaryOperatorCall call) {
        return new BoundExpression.Call(call.operator(), List.of(call.operand()), call.span());
    }

    /// Lowers the call that `call` makes with its operands swapped, after evaluating them left to right.
    private BoundExpression lowerSwappedCall(BoundExpression.OperatorCall call) {
        var parameterTypes = call.operator().parameterTypes();
        var operands = new ScalarOperands();
        addOperand(operands, call.left(), parameterTypes.get(1));
        var leftScalarCount = operands.scalars().size();
        addOperand(operands, call.right(), parameterTypes.get(0));
        if (!operands.completes()) {
            return operands.toExpansion().neverValue(call.type(), call.span());
        }
        operands.storeImpureScalars();
        var scalars = operands.scalars();
        var arguments = new ArrayList<>(scalars.subList(leftScalarCount, scalars.size()));
        arguments.addAll(scalars.subList(0, leftScalarCount));
        var lowered = new BoundExpression.Call(call.operator(), arguments, call.span());
        return operands.toExpansion().around(lowered, call.span());
    }

    /// Returns whether a call of `call`'s function passes some argument as several scalars, or none, or returns a
    /// compound value.
    static boolean takesCompoundValues(BoundExpression.Call call) {
        var function = call.function();
        if (Layouts.isCompound(function.returnType())) {
            return true;
        }
        for (var type : function.parameterTypes()) {
            if (Layouts.isCompound(type)) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether a start of `function`, a coroutine function, passes some argument as several scalars, or
    /// none.
    static boolean takesCompoundParameters(FunctionSymbol function) {
        for (var type : function.parameterTypes()) {
            if (Layouts.isCompound(type)) {
                return true;
            }
        }
        return false;
    }

    /// Returns `compound`, an expression of a compound type, taken apart.
    Expansion expand(BoundExpression compound) {
        return switch (compound) {
            case BoundExpression.LocalRead _,
                    BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _ ->
                lowerer.ownership().borrowed(compound, Expansion.of(scalarReadsOf(compound)));
            case BoundExpression.StructConstruction construction -> expandConstruction(construction);
            case BoundExpression.VariantConstruction construction -> expandVariantConstruction(construction);
            case BoundExpression.CompoundConstant constant -> Expansion.of(constantScalars(constant));
            case BoundExpression.FieldRead read -> expandFieldRead(read);
            case BoundExpression.Call _, BoundExpression.ValueCall _, BoundExpression.JoinResult _ ->
                expandScriptCall(compound);
            case BoundExpression.CollectionExpression collection ->
                lowerer.collections().expand(collection);
            case BoundExpression.BlockValue block -> resultLocals.expandBlock(block);
            case BoundExpression.IfValue ifValue -> expandIf(ifValue);
            case BoundExpression.MatchValue match -> matches.expandValue(match);
            case BoundExpression.JavaCall _, BoundExpression.JavaNew _, BoundExpression.HostFunctionCall _ ->
                expandJavaCall(compound);
            default -> expandOperation(compound);
        };
    }

    /// Returns the scalars of `constant`: a literal for each, and the installation's empty storage for an empty
    /// collection, which a field default `= []` gives (milestone 5 design 1.2).
    private List<BoundExpression> constantScalars(BoundExpression.CompoundConstant constant) {
        var scalars = new ArrayList<BoundExpression>();
        for (var value : constant.values()) {
            scalars.add(
                    value instanceof BoundExpression.EmptyCollection empty
                            ? lowerer.collections().emptyStorage(empty)
                            : value);
        }
        return scalars;
    }

    /// Returns the reads of the scalars of the variable `read` reads: a compound local's scalar locals, the columns
    /// of the element a `for var` alias is, or the cells of a compound module variable or of a global variable of a
    /// struct type.
    private List<BoundExpression> scalarReadsOf(BoundExpression read) {
        return switch (read) {
            case BoundExpression.LocalRead local
            when Aliases.isAliasRead(local) -> lowerer.collections().aliases().readsOf(local);
            case BoundExpression.LocalRead local -> checkedReadsOf(scalarsOf(local.variable()), local.span());
            case BoundExpression.ModuleVariableRead variable ->
                moduleVariables.readsOf(variable.variable(), variable.span());
            case BoundExpression.GlobalVariableRead global ->
                globalVariables.readsOf(global.path(), global.signature(), global.span());
            default -> throw new IllegalArgumentException("not a read of a variable: " + read);
        };
    }

    /// Returns `compound`, an operation that gives a compound value, taken apart: a call of an operator definition
    /// (milestone 4 design 5), as the call of the operator's function it makes; an operation of the built-in
    /// structs, expanded inline (design 7.9); a call of a built-in whose value is an `Option` (design 3.6); a Java
    /// field read of a record type (design 8.2).
    private Expansion expandOperation(BoundExpression compound) {
        return switch (compound) {
            case BoundExpression.VectorOperation operation -> vectors.expand(operation);
            case BoundExpression.OperatorCall call -> expandCall(callOf(call));
            case BoundExpression.UnaryOperatorCall call -> expandCall(callOf(call));
            case BoundExpression.BuiltinCall call -> optionCalls.expand(call);
            case BoundExpression.JavaFieldRead read -> records.expand(read);
            default -> throw new IllegalStateException("not lowered: " + compound);
        };
    }

    /// Returns `call`, a Java call, a construction or a host function call of a compound type, taken apart: a mapped
    /// call as its `Result` (design 7.8), else a call whose value is a record (design 8.2).
    private Expansion expandJavaCall(BoundExpression call) {
        return call.type() instanceof ResultType ? materialisation.expand(call, true) : records.expand(call);
    }

    /// Returns `call`, a Java call, a construction or a host function call that takes a record declared or
    /// mapped as a struct (design 8.2), lowered: its receiver, if any, and its arguments gathered left to right
    /// (rule 1), each going to a record built into its record object, then the call itself, the one scalar of the
    /// expansion.
    Expansion expandRecordArguments(BoundExpression call) {
        var span = call.span();
        return switch (call) {
            case BoundExpression.JavaCall javaCall -> {
                var method = javaCall.method();
                var operands = javaOperands(
                        javaCall.receiver(), javaCall.arguments(), method.parameters(), javaCall.nameSpan());
                if (!operands.completes()) {
                    yield operands;
                }
                var scalars = operands.scalars();
                var receiver = javaCall.receiver() == null ? null : scalars.getFirst();
                var arguments = receiver == null ? scalars : scalars.subList(1, scalars.size());
                var lowered = new BoundExpression.JavaCall(
                        method, receiver, arguments, javaCall.mapping(), javaCall.nameSpan(), span);
                yield new Expansion(operands.prelude(), List.of(lowered), true);
            }
            case BoundExpression.JavaNew construction -> {
                var constructor = construction.constructor();
                var operands = javaOperands(null, construction.arguments(), constructor.parameters(), span);
                if (!operands.completes()) {
                    yield operands;
                }
                var lowered =
                        new BoundExpression.JavaNew(constructor, operands.scalars(), construction.mapping(), span);
                yield new Expansion(operands.prelude(), List.of(lowered), true);
            }
            case BoundExpression.HostFunctionCall hostCall -> expandHostRecordArguments(hostCall);
            default -> throw new IllegalArgumentException("not a Java call nor a construction: " + call);
        };
    }

    /// Returns `call`, a host function call that takes a struct, lowered: its arguments gathered left to right, each
    /// struct going to the record of the class the function's JVM type names, a new one for each call, then the
    /// call itself, the one scalar of the expansion (design 8.2).
    private Expansion expandHostRecordArguments(BoundExpression.HostFunctionCall call) {
        var signature = call.signature();
        var span = call.span();
        var operands = new ScalarOperands();
        for (var index = 0; index < call.arguments().size(); index++) {
            var argument = call.arguments().get(index);
            if (Layouts.isCompound(signature.parameterTypes().get(index))) {
                var recordClass = signature.methodType().parameterType(index);
                operands.add(
                        records.toRecord(argument, recordClass, span),
                        List.of(JavaTypes.recordObjectType(recordClass, false)));
            } else {
                operands.addScalar(lowerer.lowerExpression(argument), argument.type());
            }
        }
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        var expansion = operands.toExpansion();
        var lowered = new BoundExpression.HostFunctionCall(call.path(), signature, expansion.scalars(), span);
        return new Expansion(expansion.prelude(), List.of(lowered), true);
    }

    /// Lowers `store`, the store of a struct in a Java field of a record type (design 8.2): its receiver, if any,
    /// then the record built from the struct, then the store. When an operand cannot complete normally, the
    /// store is never made.
    List<BoundStatement> lowerRecordFieldStore(BoundStatement.JavaFieldAssignment store) {
        var field = store.field();
        var operands = javaOperands(store.receiver(), List.of(store.value()), List.of(field.type()), store.span());
        var statements = new ArrayList<>(operands.prelude());
        if (operands.completes()) {
            var scalars = operands.scalars();
            var receiver = store.receiver() == null ? null : scalars.getFirst();
            statements.add(new BoundStatement.JavaFieldAssignment(field, receiver, scalars.getLast(), store.span()));
        }
        return statements;
    }

    /// Returns the operands of a Java member taken apart, in order: `receiver`, if not `null`, then each of
    /// `values`, going to Java as the type of `types` at its index, which for a record declared or mapped as a
    /// struct is the record object built from it, under the line of `lineSpan`.
    private Expansion javaOperands(
            @Nullable BoundExpression receiver,
            List<BoundExpression> values,
            List<JavaValueType> types,
            SourceSpan lineSpan) {
        var operands = new ScalarOperands();
        if (receiver != null) {
            operands.addScalar(lowerer.lowerExpression(receiver), receiver.type());
        }
        for (var index = 0; index < values.size(); index++) {
            var value = values.get(index);
            if (types.get(index) instanceof JavaValueType.StructRecord recordType) {
                operands.add(
                        records.toRecord(value, recordType.javaClass(), lineSpan),
                        List.of(JavaTypes.heldType(recordType)));
            } else {
                operands.addScalar(lowerer.lowerExpression(value), value.type());
            }
        }
        return operands.toExpansion();
    }

    /// Returns whether one of the parameters of `member`, a Java method or constructor, is a record declared or
    /// mapped as a struct.
    static boolean takesRecord(JavaMethod member) {
        for (var parameter : member.parameters()) {
            if (parameter instanceof JavaValueType.StructRecord) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether one of the parameters of a host function of `signature` is a struct, which crosses as a
    /// record (design 8.2).
    static boolean takesRecord(FunctionSignature signature) {
        for (var type : signature.parameterTypes()) {
            if (Layouts.isCompound(type)) {
                return true;
            }
        }
        return false;
    }

    /// Returns `call`, a mapped Java call, taken apart into the scalars of its `Result`, whose error is stored only
    /// if `errorRead`.
    Expansion materialise(BoundExpression call, boolean errorRead) {
        return materialisation.expand(call, errorRead);
    }

    /// Returns the compound `if` value `ifValue` taken apart: as a lowered match when an arm matches a pattern.
    private Expansion expandIf(BoundExpression.IfValue ifValue) {
        return MatchLowering.hasPatternMatch(ifValue.arms())
                ? matches.expandIfValue(ifValue)
                : resultLocals.expandIf(ifValue);
    }

    /// Stores the compound `value` in the scalar places `targets` (rule 4): its prelude, then one scalar
    /// assignment, which reads every scalar before it writes any. A value holding collections is owned, and the
    /// collections the places held are released after the store (milestone 5 design 2.6, R2).
    List<BoundStatement> assignWhole(List<ScalarPlace> targets, BoundExpression value, SourceSpan span) {
        if (layouts.holdsCounted(value.type())) {
            return lowerer.ownership().replace(targets, value, span);
        }
        var expansion = expand(value);
        var statements = new ArrayList<>(expansion.prelude());
        if (expansion.completes()) {
            statements.add(new BoundStatement.ScalarAssignment(targets, expansion.scalars(), span));
        }
        return statements;
    }

    /// Stores the compound `value` in the scalar places `targets`, which hold no counted reference yet: as
    /// [#assignWhole], but with nothing to release.
    List<BoundStatement> initialiseWhole(List<ScalarPlace> targets, BoundExpression value, SourceSpan span) {
        if (layouts.holdsCounted(value.type())) {
            return lowerer.ownership().initialise(targets, value, span);
        }
        return assignWhole(targets, value, span);
    }

    /// `let _ = value;` of a compound value: the statements that evaluate it. A mapped Java call is materialised
    /// without its error, which nothing reads, so a mapped exception is dropped with the rest instead of trapping.
    private List<BoundStatement> discardWhole(BoundExpression value) {
        var isMappedCall = (value instanceof BoundExpression.JavaCall || value instanceof BoundExpression.JavaNew)
                && value.type() instanceof ResultType;
        var expansion = isMappedCall ? materialise(value, false) : expand(value);
        return expansion.discarded();
    }

    /// `let p = value;`: the declarations of the scalar locals, each with its scalar. A local's own scalars cannot
    /// be read by its initialiser, so storing each as it is evaluated is the same as storing them all at the end. A
    /// value holding collections is owned, and moved into the locals (milestone 5 design 2.6, declarations). A
    /// counted local's owner is cleared as soon as the local takes its scalar: a later scalar may trap, and the
    /// cleanup handler would release both the local and an owner not cleared yet. A hidden local's owner, which
    /// the cleanup handler releases in its place, is cleared after the last scalar.
    private List<BoundStatement> lowerDeclaration(BoundStatement.VariableDeclaration declaration) {
        var initializer = declaration.initializer();
        var ownership = lowerer.ownership();
        var counted = layouts.holdsCounted(initializer.type());
        var value = counted ? ownership.owned(initializer) : expand(initializer);
        var statements = new ArrayList<>(value.prelude());
        if (value.completes()) {
            var targets = scalarsOf(declaration.variable());
            var later = new ArrayList<BoundStatement>();
            for (var index = 0; index < targets.size(); index++) {
                var target = targets.get(index);
                var scalar = value.scalars().get(index);
                statements.add(new BoundStatement.VariableDeclaration(target, scalar, declaration.span()));
                var owner = counted ? CompoundOwnership.ownerOf(scalar) : null;
                if (owner != null) {
                    // A counted local releases what it holds itself; any other keeps its owner until the end.
                    (target.isCounted() ? statements : later).add(RuntimeCalls.clear(owner, declaration.span()));
                }
            }
            statements.addAll(later);
        }
        return statements;
    }

    /// A top-level `let` or `var` of a compound type: its initialiser becomes the function `$init$name`, which returns
    /// the value as any function does, and the module initialiser stores the call's scalars in the variable's cells
    /// (design 7.6). An initialiser that cannot complete normally stays inline, where nothing follows it, as for a
    /// scalar variable.
    private List<BoundStatement> lowerModuleVariableDeclaration(BoundStatement.ModuleVariableDeclaration declaration) {
        var variable = declaration.variable();
        var initializer = declaration.initializer();
        if (!ExpressionCompletion.completesNormally(initializer)) {
            return expand(initializer).discarded();
        }
        var span = declaration.span();
        var function = new FunctionSymbol(
                ScriptStacks.VARIABLE_INITIALIZER_PREFIX + variable.name(),
                List.of(),
                variable.type(),
                false,
                true,
                span);
        var body = new BoundBlock(
                List.of(new BoundStatement.Return(initializer, initializer.span())), null, false, initializer.span());
        initializers.add(new BoundFunction(function, List.of(), lowerer.lowerBlock(body)));
        return initialiseWhole(
                moduleVariables.placesOf(variable), new BoundExpression.Call(function, List.of(), span), span);
    }

    /// `return value;` of a compound value (rule 6): its scalars, each first stored in a hidden local unless it is a
    /// literal or a read of a local, then the register writes of all but the first, then the return of the first.
    /// So nothing but constants and local loads lies between the first register write and the return.
    private List<BoundStatement> lowerReturn(BoundStatement.Return returnStatement) {
        var value = requireNonNull(returnStatement.value());
        var layout = layouts.layoutOf(value.type());
        var operands = new ScalarOperands();
        operands.add(returnedValue(value), scalarTypesOf(value.type()));
        if (!operands.completes()) {
            return operands.toExpansion().prelude();
        }
        // In a body that handles collections, the value is computed before the return releases what it leaves.
        var counting = lowerer.collections().counting();
        if ((counting || layout.scalarCount() > 1) && !operands.allLocalReadsOrLiterals()) {
            operands.storeImpureScalars();
        }
        var expansion = operands.toExpansion();
        var statements = new ArrayList<>(expansion.prelude());
        if (counting) {
            statements.add(new BoundStatement.ExitCleanup(null, returnStatement.span()));
        }
        statements.addAll(RegisterTransfers.returnOf(expansion.scalars(), layout, returnStatement.span()));
        return statements;
    }

    /// Returns `value`, the value of a `return`, taken apart: a value holding collections owned, then moved out of
    /// its counted locals, which the return's exit releases (milestone 5 design 2.6).
    private Expansion returnedValue(BoundExpression value) {
        var ownership = lowerer.ownership();
        if (!layouts.holdsCounted(value.type())) {
            return expand(value);
        }
        return CompoundOwnership.movedOut(ownership.owned(value), value.span());
    }

    private static boolean returnsCompoundValue(BoundStatement.Return returnStatement) {
        var value = returnStatement.value();
        return value != null && Layouts.isCompound(value.type());
    }

    /// `hero.position.x = value;`: a store in the scalars of the field, a slice of the root's, which are locals or the
    /// cells of a module variable or of a global variable.
    private List<BoundStatement> lowerFieldStore(BoundStatement.FieldStore store) {
        var place = store.place();
        var offset = 0;
        var type = rootTypeOf(place.root());
        for (var field : place.path()) {
            offset += fieldOffset(type, field);
            type = field.type();
        }
        var targets = rootPlacesOf(place.root()).subList(offset, offset + scalarCount(type));
        if (Layouts.isCompound(type) || type instanceof CountedType) {
            return assignWhole(targets, store.value(), store.span());
        }
        var value = lowerer.lowerExpression(store.value());
        if (!completes(value)) {
            return List.of(asStatement(value, store.span()));
        }
        return List.of(
                switch (targets.getFirst()) {
                    case ScalarPlace.LocalPlace(var local) -> new BoundStatement.Assignment(local, value, store.span());
                    case ScalarPlace.CellPlace(var variable) ->
                        new BoundStatement.ModuleVariableAssignment(variable, value, store.span());
                    case ScalarPlace.GlobalCellPlace global ->
                        new BoundStatement.ScalarAssignment(List.of(global), List.of(value), store.span());
                });
    }

    /// Returns the places of the scalars of `root`, the root of a place reached through elements, which may be a
    /// local or a module variable of a collection type, held by itself or by its cell.
    List<ScalarPlace> placesOfRoot(FieldPlace.PlaceRoot root) {
        if (Layouts.isCompound(rootTypeOf(root))) {
            return rootPlacesOf(root);
        }
        return switch (root) {
            case FieldPlace.PlaceRoot.LocalRoot(var local) -> List.of(new ScalarPlace.LocalPlace(local));
            case FieldPlace.PlaceRoot.ModuleVariableRoot(var variable) -> List.of(new ScalarPlace.CellPlace(variable));
            case FieldPlace.PlaceRoot.GlobalVariableRoot(var path, var signature) ->
                globalVariables.placesOf(path, signature);
            case FieldPlace.PlaceRoot.HostArrayRoot hostArray -> throw neverReplaced(hostArray);
        };
    }

    /// Returns the reads of the scalars of `root`, in the order of [#placesOfRoot].
    List<BoundExpression> readsOfRoot(FieldPlace.PlaceRoot root, SourceSpan span) {
        return switch (root) {
            case FieldPlace.PlaceRoot.LocalRoot(var local) ->
                Layouts.isCompound(local.type())
                        ? readsOf(scalarsOf(local), span)
                        : List.of(new BoundExpression.LocalRead(local, span));
            case FieldPlace.PlaceRoot.ModuleVariableRoot(var variable) ->
                Layouts.isCompound(variable.type())
                        ? moduleVariables.readsOf(variable, span)
                        : List.of(new BoundExpression.ModuleVariableRead(variable, span));
            case FieldPlace.PlaceRoot.GlobalVariableRoot(var path, var signature) ->
                globalVariables.readsOf(path, signature, span);
            case FieldPlace.PlaceRoot.HostArrayRoot(var path, var signature) ->
                List.of(new BoundExpression.HostArrayRead(path, signature, span));
        };
    }

    static Type rootTypeOf(FieldPlace.PlaceRoot root) {
        return switch (root) {
            case FieldPlace.PlaceRoot.LocalRoot(var local) -> local.type();
            case FieldPlace.PlaceRoot.ModuleVariableRoot(var variable) -> variable.type();
            case FieldPlace.PlaceRoot.GlobalVariableRoot(var _, var signature) -> signature.type();
            case FieldPlace.PlaceRoot.HostArrayRoot(var _, var signature) -> signature.type();
        };
    }

    private List<ScalarPlace> rootPlacesOf(FieldPlace.PlaceRoot root) {
        return switch (root) {
            case FieldPlace.PlaceRoot.LocalRoot(var local) -> localPlaces(scalarsOf(local));
            case FieldPlace.PlaceRoot.ModuleVariableRoot(var variable) -> moduleVariables.placesOf(variable);
            case FieldPlace.PlaceRoot.GlobalVariableRoot(var path, var signature) ->
                globalVariables.placesOf(path, signature);
            case FieldPlace.PlaceRoot.HostArrayRoot hostArray -> throw neverReplaced(hostArray);
        };
    }

    /// Returns the failure of a store into the root of a place that is a host array, which is never replaced: its
    /// assignment is E0286, and a change of its elements resolves it with a loan check (milestone 5 design 6.3).
    private static IllegalStateException neverReplaced(FieldPlace.PlaceRoot.HostArrayRoot root) {
        return new IllegalStateException("a host array is never replaced: " + root.path());
    }

    /// A call of a function of the module, or through a function value, returning a compound value.
    private Expansion expandScriptCall(BoundExpression call) {
        return switch (call) {
            case BoundExpression.Call direct -> expandFramedCall(direct);
            case BoundExpression.ValueCall throughValue -> expandValueCallOrDirect(throughValue);
            case BoundExpression.JoinResult result -> expandJoinResult(result);
            default -> throw new IllegalArgumentException("not a call of a script function: " + call);
        };
    }

    /// A call through a function value returning a compound value, or the call of a direct lambda
    /// (milestone 6 design 2.2).
    private Expansion expandValueCallOrDirect(BoundExpression.ValueCall call) {
        var direct = lowerer.lambdas().directCall(call);
        return direct != null ? expand(direct) : expandFramedValueCall(call);
    }

    /// A call through a function value returning a compound value, in an operation frame of its own, since its
    /// callee is counted (milestone 6 design F6).
    private Expansion expandFramedValueCall(BoundExpression.ValueCall call) {
        var frames = lowerer.collections().frames();
        var frame = frames.openOperation(Operands.of(call), true, call.span());
        return frames.closeExpansion(frame, expandValueCall(call));
    }

    /// A call through a function value returning a compound value: its callee and arguments after rule 1, then
    /// the call, whose scalars come back through the return registers (rule 6), its counted ones owned.
    private Expansion expandValueCall(BoundExpression.ValueCall call) {
        var operands = valueCallOperands(call);
        if (!operands.completes()) {
            return operands;
        }
        var lowered = valueCallOf(call, operands.scalars());
        var result = RegisterTransfers.callResult(operands.prelude(), lowered, layouts.layoutOf(call.type()));
        return lowerer.ownership().adoptResult(result, call.type());
    }

    /// Returns the callee of `call`, then its arguments, taken apart: each compound argument as its scalars,
    /// after rule 1.
    private Expansion valueCallOperands(BoundExpression.ValueCall call) {
        var operands = new ScalarOperands();
        addOperand(operands, call.callee(), call.functionType());
        var parameterTypes = call.functionType().parameterTypes();
        for (var index = 0; index < parameterTypes.size(); index++) {
            addOperand(operands, call.arguments().get(index), parameterTypes.get(index));
        }
        return operands.toExpansion();
    }

    /// Returns the call `call` makes with `scalars`, its lowered callee then the scalars of its arguments.
    private static BoundExpression.ValueCall valueCallOf(
            BoundExpression.ValueCall call, List<BoundExpression> scalars) {
        return new BoundExpression.ValueCall(scalars.getFirst(), scalars.subList(1, scalars.size()), call.span());
    }

    /// A call of a function returning a compound value, in an operation frame of its own when it takes collections
    /// (milestone 5 design 2.3).
    private Expansion expandFramedCall(BoundExpression.Call call) {
        if (!lowerer.collections().anyCollection(call.arguments())) {
            return expandCall(call);
        }
        var frames = lowerer.collections().frames();
        var frame = frames.openOperation(call.arguments(), true, call.span());
        return frames.closeExpansion(frame, expandCall(call));
    }

    /// A call of a function returning a compound value: its arguments after rule 1, then the call, whose scalars
    /// come back through the return registers (rule 6); its collections are owned (milestone 5 design 2.6).
    private Expansion expandCall(BoundExpression.Call call) {
        var arguments = expandArguments(call);
        if (!arguments.completes()) {
            return arguments;
        }
        var lowered = new BoundExpression.Call(call.function(), arguments.scalars(), call.span());
        var result = RegisterTransfers.callResult(arguments.prelude(), lowered, layouts.layoutOf(call.type()));
        return lowerer.ownership().adoptResult(result, call.type());
    }

    /// The result of a coroutine's child that a join delivers (milestone 10 design 4.6): taken as a call's, its
    /// first scalar the take's value and the others from the return registers (rule 6), its counted ones owned.
    private Expansion expandJoinResult(BoundExpression.JoinResult result) {
        var taken = RegisterTransfers.callResult(List.of(), result, layouts.layoutOf(result.type()));
        return lowerer.ownership().adoptResult(taken, result.type());
    }

    /// Returns the arguments of `call` taken apart: each compound one as its scalars (design 7.3), after rule 1.
    private Expansion expandArguments(BoundExpression.Call call) {
        var operands = new ScalarOperands();
        var parameterTypes = call.function().parameterTypes();
        for (var index = 0; index < parameterTypes.size(); index++) {
            addOperand(operands, call.arguments().get(index), parameterTypes.get(index));
        }
        return operands.toExpansion();
    }

    /// A construction: its initialisers in written order (design 1.2), then arranged in layout order. When an
    /// initialiser that is not pure would move ahead of another one, each that is not pure is first stored in a
    /// hidden local (rule 3).
    private Expansion expandConstruction(BoundExpression.StructConstruction construction) {
        var operands = new ScalarOperands();
        var positions = new ArrayList<Integer>();
        for (var value : construction.values()) {
            var field = value.field();
            var offset = fieldOffset(construction.type(), field);
            var count = scalarCount(field.type());
            addFieldValue(operands, value.value(), field.type());
            for (var index = 0; index < count; index++) {
                positions.add(offset + index);
            }
        }
        return arranged(operands, positions, new BoundExpression[positions.size()]);
    }

    /// A variant of a sum type: its tag, then its values in written order arranged at their fields' slots, as a
    /// struct construction arranges its initialisers (rule 3), and every slot the variant does not use written `0`,
    /// `0.0f` or `null` (design 7.1).
    private Expansion expandVariantConstruction(BoundExpression.VariantConstruction construction) {
        var type = construction.type();
        var span = construction.span();
        var operands = new ScalarOperands();
        var positions = new ArrayList<Integer>();
        for (var value : construction.values()) {
            var field = value.field();
            addFieldValue(operands, value.value(), field.type());
            positions.addAll(layouts.fieldSlots(type, construction.tag(), construction.fieldIndexOf(field)));
        }
        var scalars = layouts.layoutOf(type).scalars();
        var layoutScalars = new BoundExpression[scalars.size()];
        layoutScalars[0] = new BoundExpression.IntegerLiteral(construction.tag(), span);
        for (var index = 1; index < scalars.size(); index++) {
            layoutScalars[index] = switch (scalars.get(index).kind()) {
                case INT -> new BoundExpression.IntegerLiteral(0, span);
                case FLOAT -> new BoundExpression.FloatLiteral(0.0f, span);
                case LONG -> new BoundExpression.LongLiteral(0L, span);
                case REFERENCE -> new BoundExpression.NullLiteral(span);
            };
        }
        return arranged(operands, positions, layoutScalars);
    }

    /// Returns the expansion of a construction whose written scalars are `operands`, each taking the scalar of
    /// `layoutScalars` at its position in `positions`; the other scalars of `layoutScalars` are kept. When a scalar
    /// that is not pure would move ahead of another one, each that is not pure is first stored in a hidden local.
    private static Expansion arranged(
            ScalarOperands operands, List<Integer> positions, BoundExpression[] layoutScalars) {
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        if (!impureScalarsKeepTheirOrder(operands.scalars(), positions)) {
            operands.storeImpureScalars();
        }
        var written = operands.toExpansion();
        for (var index = 0; index < positions.size(); index++) {
            layoutScalars[positions.get(index)] = written.scalars().get(index);
        }
        return new Expansion(written.prelude(), Arrays.asList(layoutScalars), true);
    }

    /// Returns whether the scalars of `scalars` that are not pure, whose layout positions are `positions`, come in
    /// layout order: arranging them in layout order then evaluates them in the order they are written.
    private static boolean impureScalarsKeepTheirOrder(List<BoundExpression> scalars, List<Integer> positions) {
        var lastPosition = -1;
        for (var index = 0; index < scalars.size(); index++) {
            if (!Purity.isPure(scalars.get(index))) {
                var position = positions.get(index);
                if (position < lastPosition) {
                    return false;
                }
                lastPosition = position;
            }
        }
        return true;
    }

    /// A field read, of a field of a field at any depth: the slice of its root's scalars that the field takes. The
    /// root's other scalars are evaluated only for their effects: when one has an effect, every scalar that is not
    /// pure is first stored in a hidden local, in order (rule 1). A field of an element reads only that field's
    /// columns (milestone 5 design 5.4 rule 1). A field of a variable is borrowed from it, protected where the
    /// operation holding it decided so; a field of any other value is owned, as that value is (design 2.3).
    Expansion expandFieldRead(BoundExpression.FieldRead read) {
        var fields = new ArrayDeque<BoundExpression.FieldRead>();
        BoundExpression root = read;
        while (root instanceof BoundExpression.FieldRead field) {
            fields.push(field);
            root = field.target();
        }
        var from = 0;
        var type = root.type();
        for (var field : fields) {
            from += fieldOffset(type, field.field());
            type = field.field().type();
        }
        var to = from + scalarCount(type);
        if (root instanceof BoundExpression.ElementRead element) {
            return lowerer.collections().readFields(element, from, to);
        }
        if (root instanceof BoundExpression.LocalRead alias && Aliases.isAliasRead(alias)) {
            // The field's columns alone, at the loop's counter (milestone 5 design 5.2).
            var columns = Expansion.of(lowerer.collections().aliases().readsOf(alias, from, to));
            return lowerer.ownership().borrowed(read, columns);
        }
        var rooted = Protections.isVariableRead(root);
        var operands = new ScalarOperands();
        operands.add(rooted ? Expansion.of(scalarReadsOf(root)) : expand(root), scalarTypesOf(root.type()));
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        if (operands.hasEffectOutside(from, to)) {
            operands.storeImpureScalars();
        }
        var slice = operands.toExpansion().slice(from, to);
        return rooted ? lowerer.ownership().borrowed(read, slice) : slice;
    }

    /// `left == right` on compound values (rule 5): for a struct, the comparison of each pair of scalars, all
    /// evaluated, combined with an eager `&`; for a sum type, the comparison of the tags, then the comparisons of
    /// the slots of the left value's variant, selected by a switch on its tag. Negated for `!=`. The comparisons
    /// read the two sides' scalars in turn, and only some of a sum type's, so when a scalar has an effect, every
    /// one that is not pure is first stored in a hidden local, in order (rule 1).
    ///
    /// On collections, it is the call of their `$equals$n` (milestone 5 design 1.6). On values holding collections,
    /// it is an operation under R3 in a frame of its own (design 2.6), and its comparisons follow the types of the
    /// fields, each collection compared by its type's `$equals$n`, and a variant's fields only when the tags are
    /// equal.
    private BoundExpression lowerEquality(BoundExpression.CompoundEquality equality) {
        if (equality.left().type() instanceof CollectionType) {
            return lowerer.collections().helperCalls().equality(equality);
        }
        if (!layouts.holdsCounted(equality.left().type())) {
            return lowerScalarEquality(equality);
        }
        var frames = lowerer.collections().frames();
        var frame = frames.openOperation(List.of(equality.left(), equality.right()), false, equality.span());
        return frames.close(frame, lowerScalarEquality(equality));
    }

    /// `left == right` on compound values, compared scalar by scalar as [#lowerEquality] says.
    private BoundExpression lowerScalarEquality(BoundExpression.CompoundEquality equality) {
        var span = equality.span();
        var type = equality.left().type();
        var scalarTypes = scalarTypesOf(type);
        var operands = new ScalarOperands();
        operands.add(expand(equality.left()), scalarTypes);
        operands.add(expand(equality.right()), scalarTypes);
        if (!operands.completes()) {
            return operands.toExpansion().neverValue(BuiltinType.BOOL, span);
        }
        if (operands.hasEffectOutside(0, 0)) {
            operands.storeImpureScalars();
        }
        var expansion = operands.toExpansion();
        var pairs = new ScalarPairs(scalarTypes, expansion.scalars(), span);
        var variants = layouts.layoutOf(type).variants();
        BoundExpression result;
        if (layouts.holdsCounted(type)) {
            result = pairs.typedEqual(type, layouts);
        } else {
            result = variants.isEmpty() ? pairs.allEqual(allSlots(scalarTypes.size())) : pairs.sumEqual(variants);
        }
        if (equality.negated()) {
            result = new BoundExpression.Unary(BoundUnaryOperator.BOOL_NOT, result, BuiltinType.BOOL, span, span);
        }
        return expansion.around(result, span);
    }

    private static List<Integer> allSlots(int count) {
        var slots = new ArrayList<Integer>();
        for (var slot = 0; slot < count; slot++) {
            slots.add(slot);
        }
        return slots;
    }

    /// Adds `operand`, the value of a parameter or field of type `type`, to `operands`: its scalars when the type is
    /// compound, else its lowered value.
    void addOperand(ScalarOperands operands, BoundExpression operand, Type type) {
        if (Layouts.isCompound(type)) {
            operands.add(expand(operand), scalarTypesOf(type));
        } else {
            operands.addScalar(lowerer.lowerExpression(operand), type);
        }
    }

    /// Adds `value`, the value of a field of type `type` in a construction, to `operands`: a value holding
    /// collections owned, each borrowed collection retained at its read, so that later initialisers cannot change
    /// it (milestone 5 design 2.6, constructions).
    private void addFieldValue(ScalarOperands operands, BoundExpression value, Type type) {
        if (layouts.holdsCounted(type)) {
            operands.add(lowerer.ownership().owned(value), scalarTypesOf(type));
        } else {
            addOperand(operands, value, type);
        }
    }

    /// Returns the scalar locals of the compound local `compound`, made at the first call.
    List<LocalVariable> scalarsOf(LocalVariable compound) {
        var known = scalarLocals.get(compound);
        if (known != null) {
            return known;
        }
        var scalars = new ArrayList<LocalVariable>();
        for (var scalar : layouts.layoutOf(compound.type()).scalars()) {
            var name = compound.name() + PATH_SEPARATOR + scalar.path();
            scalars.add(new LocalVariable(name, scalar.type(), compound.kind(), compound.declarationSpan()));
        }
        var made = List.copyOf(scalars);
        scalarLocals.put(compound, made);
        return made;
    }

    /// Returns the reads of `locals`, the scalar locals of a compound local, each read of a counted capture scalar
    /// of the lambda being lowered preceded by the borrow checker's check (plan refinement 10).
    private List<BoundExpression> checkedReadsOf(List<LocalVariable> locals, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var read : readsOf(locals, span)) {
            reads.add(lowerer.lambdas().checked(read));
        }
        return reads;
    }

    private static List<BoundExpression> readsOf(List<LocalVariable> locals, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var local : locals) {
            reads.add(new BoundExpression.LocalRead(local, span));
        }
        return reads;
    }

    /// Returns the index of the first scalar of `field` in the layout of `type`, the struct that declares it.
    int fieldOffset(Type type, FieldSymbol field) {
        if (!(type instanceof StructType struct)) {
            throw new IllegalArgumentException("not a struct type: " + type.displayName());
        }
        var offset = 0;
        for (var candidate : struct.symbol().fields()) {
            if (candidate == field) {
                return offset;
            }
            offset += scalarCount(candidate.type());
        }
        throw new IllegalArgumentException("'" + field.name() + "' is not a field of " + type.displayName());
    }

    private int scalarCount(Type type) {
        return layouts.layoutOf(type).scalarCount();
    }

    private List<Type> scalarTypesOf(Type type) {
        var types = new ArrayList<Type>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            types.add(scalar.type());
        }
        return types;
    }

    private static List<ScalarPlace> localPlaces(List<LocalVariable> locals) {
        var places = new ArrayList<ScalarPlace>();
        for (var local : locals) {
            places.add(new ScalarPlace.LocalPlace(local));
        }
        return places;
    }

    /// Returns the error for a compound value where the checker allows only a scalar one.
    private static IllegalStateException notScalar(BoundExpression compound) {
        return new IllegalStateException("a compound value where a scalar is expected: " + compound);
    }
}
