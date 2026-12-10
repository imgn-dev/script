package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.java.JavaValueType;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.JavaTypes;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Takes apart the records that Java gives scripts (milestone 4 design 8.2, Java to script): the result of a Java
/// call, or the value of a Java field, whose type is a record declared or mapped as a struct.
///
/// The call or read stores the record object in a hidden local; code generation checks it for `null` first when
/// its position is non-null, so a `null` record traps with `java returned null`. Then one
/// [BoundExpression.RecordAccessor] per component reads the struct's scalars, in component order, which is the
/// fields' order: a nested record is stored in a hidden local of its own and read the same way, and code
/// generation checks each non-null `String`, declared-class and record component. Nothing is allocated.
///
/// A record that may be `null` is an `Option` of its struct: result locals are declared with neutral values, then
/// an `if` on the record object writes the tag of `None` for `null`, else the tag of `Some` and the struct's
/// scalars into the slots of `Some`.
///
/// A call that maps exceptions to results materialises a `Result` that holds the record object
/// ([ResultMaterialisation]); then the components of an `Ok` are read, so an exception of an accessor traps, it
/// never becomes an `Err` (design 7.8).
final class RecordLowering {

    /// The name of the hidden locals that hold record objects; hidden variables are never shown, so it is only for
    /// reading lowered trees.
    private static final String RECORD_NAME = "record";

    private final Lowerer lowerer;
    private final ResultLocals resultLocals;
    private final Layouts layouts;

    RecordLowering(Lowerer lowerer, ResultLocals resultLocals, Layouts layouts) {
        this.lowerer = lowerer;
        this.resultLocals = resultLocals;
        this.layouts = layouts;
    }

    /// Returns `javaValue`, a Java call that maps no exception or a Java field read whose value is a record, taken
    /// apart: its operands lowered, the record object stored, then its components read.
    Expansion expand(BoundExpression javaValue) {
        var lowered = lowerer.lowerExpression(javaValue);
        var span = javaValue.span();
        if (!completes(lowered)) {
            return Expansion.never(List.of(asStatement(lowered, span)));
        }
        var valueType = javaValueTypeOf(javaValue);
        var record = new LocalVariable(RECORD_NAME, JavaTypes.heldType(valueType), LocalKind.HIDDEN, span);
        var value = fromRecord(record, valueType.javaClass(), javaValue.type(), lineSpanOf(javaValue));
        return after(new BoundStatement.VariableDeclaration(record, lowered, span), value);
    }

    /// Returns the `Result` of `materialised`, a mapped call whose value is a record of the class `recordClass`, of
    /// the type `resultType`, taken apart: after the call, which holds the record object in a slot of `Ok`, an `if`
    /// on the tag reads the record's components into the slots of `Ok`, or copies the error into those of `Err`.
    Expansion expandMaterialised(
            BoundStatement.MaterialisedCall materialised, Class<?> recordClass, ResultType resultType) {
        var span = lineSpanOf(materialised.call());
        var heldType = materialised.heldType();
        var held = materialised.targets();
        var results = resultLocals.resultLocals(resultType, span);
        var okRecord =
                held.get(layouts.fieldSlots(heldType, BuiltinVariants.OK_TAG, 0).getFirst());
        var ok = fromRecord(okRecord, recordClass, resultType.valueType(), span);
        var okStatements = new ArrayList<>(ok.prelude());
        okStatements.add(variantAssignment(results, resultType, BuiltinVariants.OK_TAG, ok.scalars(), span));
        var errors = new ArrayList<BoundExpression>();
        for (var slot : layouts.fieldSlots(heldType, BuiltinVariants.ERR_TAG, 0)) {
            errors.add(new BoundExpression.LocalRead(held.get(slot), span));
        }
        var errStatements = List.of(variantAssignment(results, resultType, BuiltinVariants.ERR_TAG, errors, span));
        var isOk = new BoundExpression.Binary(
                BoundBinaryOperator.I32_EQUAL,
                new BoundExpression.LocalRead(held.getFirst(), span),
                new BoundExpression.IntegerLiteral(BuiltinVariants.OK_TAG, span),
                BuiltinType.BOOL,
                span,
                span);
        var ifStatement = ifElse(isOk, okStatements, errStatements, span);
        var value = ResultLocals.withResults(results, List.of(ifStatement), true);
        return after(materialised, value);
    }

    /// Returns the value of the record object that `record` holds, of the class `recordClass`, as a value of
    /// `type`: its struct, when the object is not `null`, or an `Option` of it.
    private Expansion fromRecord(LocalVariable record, Class<?> recordClass, Type type, SourceSpan span) {
        if (type instanceof OptionType option) {
            return fromNullableRecord(record, recordClass, option, span);
        }
        return fromNonNullRecord(record, recordClass, (StructType) type, span);
    }

    /// Returns the struct `type` read from the record object that `record` holds: one accessor call per component,
    /// in order, a nested record first stored in a hidden local of its own.
    private Expansion fromNonNullRecord(LocalVariable record, Class<?> recordClass, StructType type, SourceSpan span) {
        var fields = type.symbol().fields();
        var components = recordClass.getRecordComponents();
        var operands = new ScalarOperands();
        for (var index = 0; index < fields.size(); index++) {
            var fieldType = fields.get(index).type();
            var component = components[index];
            if (Layouts.isCompound(fieldType)) {
                var nullable = fieldType instanceof OptionType;
                var nestedType = JavaTypes.recordObjectType(component.getType(), nullable);
                var nested = new LocalVariable(RECORD_NAME, nestedType, LocalKind.HIDDEN, span);
                var read = new BoundExpression.RecordAccessor(record, component, nestedType, span);
                var value = fromRecord(nested, component.getType(), fieldType, span);
                var declaration = new BoundStatement.VariableDeclaration(nested, read, span);
                operands.add(after(declaration, value), scalarTypesOf(fieldType));
            } else {
                operands.addScalar(new BoundExpression.RecordAccessor(record, component, fieldType, span), fieldType);
            }
        }
        return operands.toExpansion();
    }

    /// Returns the `Option` `type` read from the record object that `record` holds, which may be `null`: `None`
    /// for `null`, with the neutral value in every other slot, else `Some` of the struct.
    private Expansion fromNullableRecord(LocalVariable record, Class<?> recordClass, OptionType type, SourceSpan span) {
        var results = resultLocals.resultLocals(type, span);
        var some = fromNonNullRecord(record, recordClass, (StructType) type.valueType(), span);
        var someStatements = new ArrayList<>(some.prelude());
        someStatements.add(variantAssignment(results, type, BuiltinVariants.SOME_TAG, some.scalars(), span));
        var none = new BoundStatement.Assignment(
                results.getFirst(), new BoundExpression.IntegerLiteral(BuiltinVariants.NONE_TAG, span), span);
        var isNull = new BoundExpression.Binary(
                BoundBinaryOperator.REFERENCE_EQUAL,
                new BoundExpression.LocalRead(record, span),
                new BoundExpression.NullLiteral(span),
                BuiltinType.BOOL,
                span,
                span);
        var ifStatement = ifElse(isNull, List.of(none), someStatements, span);
        return ResultLocals.withResults(results, List.of(ifStatement), true);
    }

    /// Returns the assignment of the variant of tag `tag` of `type`, an `Option` or a `Result`, whose one field has
    /// the scalars `values`, to `results`, the result locals of `type`: the tag, then each scalar into its
    /// slot. The other slots keep their values.
    private BoundStatement variantAssignment(
            List<LocalVariable> results, Type type, int tag, List<BoundExpression> values, SourceSpan span) {
        var places = new ArrayList<ScalarPlace>();
        var sources = new ArrayList<BoundExpression>();
        places.add(new ScalarPlace.LocalPlace(results.getFirst()));
        sources.add(new BoundExpression.IntegerLiteral(tag, span));
        var slots = layouts.fieldSlots(type, tag, 0);
        for (var index = 0; index < slots.size(); index++) {
            places.add(new ScalarPlace.LocalPlace(results.get(slots.get(index))));
            sources.add(values.get(index));
        }
        return new BoundStatement.ScalarAssignment(places, sources, span);
    }

    /// Returns `if condition { then } else { otherwise }`, as statements that complete normally.
    private static BoundStatement ifElse(
            BoundExpression condition, List<BoundStatement> then, List<BoundStatement> otherwise, SourceSpan span) {
        var arm = new BoundIfArm(new BoundCondition.BooleanCondition(condition), block(then, span));
        return new BoundStatement.If(List.of(arm), block(otherwise, span), true, span);
    }

    private static BoundBlock block(List<BoundStatement> statements, SourceSpan span) {
        return new BoundBlock(statements, null, true, span);
    }

    /// Returns `value` evaluated after `statement`.
    private static Expansion after(BoundStatement statement, Expansion value) {
        var prelude = new ArrayList<BoundStatement>();
        prelude.add(statement);
        prelude.addAll(value.prelude());
        return new Expansion(prelude, value.scalars(), value.completes());
    }

    private List<Type> scalarTypesOf(Type type) {
        var types = new ArrayList<Type>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            types.add(scalar.type());
        }
        return types;
    }

    /// Returns the span whose line a trap of an accessor reports: the name of a called method, as for the trap of
    /// the call itself, else the whole expression.
    private static SourceSpan lineSpanOf(BoundExpression javaValue) {
        return javaValue instanceof BoundExpression.JavaCall call ? call.nameSpan() : javaValue.span();
    }

    /// Returns the type of the value of `javaValue`, a Java call or field read, as its member declares it.
    private static JavaValueType javaValueTypeOf(BoundExpression javaValue) {
        return switch (javaValue) {
            case BoundExpression.JavaCall call -> call.method().result();
            case BoundExpression.JavaFieldRead read -> read.field().type();
            default -> throw new IllegalArgumentException("not a Java call nor a Java field read: " + javaValue);
        };
    }

    /// Returns the record class of the value of `call`, a Java call that maps exceptions to results, or `null` when
    /// its value is not a record declared or mapped as a struct.
    static @Nullable Class<?> recordClassOf(BoundExpression call) {
        if (call instanceof BoundExpression.JavaCall javaCall
                && javaCall.method().result() instanceof JavaValueType.StructRecord structRecord) {
            return structRecord.javaClass();
        }
        return null;
    }
}
