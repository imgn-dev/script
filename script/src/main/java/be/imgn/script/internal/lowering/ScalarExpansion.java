package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Takes the values of compound types apart into their scalars (milestone 4 design 7.5, rules 1 to 5), for the
/// [Lowerer]: after it, the tree holds only scalar values.
///
/// - A compound local becomes one local per scalar of its layout, named `name$path` (`p$x`, `hero$position$x`), with
///   the local's kind and span, so a hidden local stays hidden; a compound parameter likewise.
/// - A compound expression becomes an [Expansion]: a read of a local, the reads of its scalar locals; a construction,
///   its initialisers in layout order, those that are not pure first stored in hidden locals, in written order,
///   when the written order differs from the layout order (rule 3); a field read, the slice of its target's scalars.
/// - An operation on compound operands, a call or an equality, gathers their scalars with [ScalarOperands] (rule 1),
///   in a value block where the operation stood when operands need hidden locals.
/// - Equality becomes the comparisons of the scalars, combined with an eager `&`, negated for `!=` (rule 5).
/// - Storing a whole value becomes a [BoundStatement.ScalarAssignment] (rule 4), or declarations of the scalar
///   locals for a `let`, whose locals no initialiser can read.
///
/// Values of compound types returned by functions, held by module variables, or produced by blocks and `if`s are
/// not compiled yet: lowering them throws [IllegalStateException].
final class ScalarExpansion {

    /// Joins a local's name and a scalar's path in the name of a scalar local, as the JVM forbids `.` in local names.
    private static final String PATH_SEPARATOR = "$";

    private final Layouts layouts;
    private final Lowerer lowerer;

    /// The scalar locals of each compound local, made at its first use. Only looked up, never iterated.
    private final Map<LocalVariable, List<LocalVariable>> scalarLocals = new HashMap<>();

    ScalarExpansion(Layouts layouts, Lowerer lowerer) {
        this.layouts = layouts;
        this.lowerer = lowerer;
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

    /// Returns whether `statement` stores or discards a compound value, which [#lowerStatement] lowers.
    static boolean handles(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Store store ->
                Layouts.isCompound(store.variable().type());
            case BoundStatement.FieldStore _ -> true;
            case BoundStatement.ExpressionStatement discarded ->
                Layouts.isCompound(discarded.expression().type());
            default -> false;
        };
    }

    /// Lowers `statement`, which [#handles] accepts, into scalar statements.
    List<BoundStatement> lowerStatement(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.VariableDeclaration declaration -> lowerDeclaration(declaration);
            case BoundStatement.Assignment assignment ->
                assignWhole(scalarsOf(assignment.variable()), assignment.value(), assignment.span());
            case BoundStatement.FieldStore store -> lowerFieldStore(store);
            case BoundStatement.ExpressionStatement discarded ->
                expand(discarded.expression()).discarded();
            default -> throw new IllegalArgumentException("not a store of a compound value: " + statement);
        };
    }

    /// Lowers `compound`, a field read or an equality whose value is a scalar, into a scalar expression.
    BoundExpression lowerScalarValue(BoundExpression.Compound compound) {
        return switch (compound) {
            case BoundExpression.FieldRead read
            when !Layouts.isCompound(read.type()) -> expandFieldRead(read).scalarValue(read.type(), read.span());
            case BoundExpression.CompoundEquality equality -> lowerEquality(equality);
            default -> throw new IllegalStateException("a compound value where a scalar is expected: " + compound);
        };
    }

    /// Lowers a call of a function that takes compound parameters: the call takes each one as its scalars (design
    /// 7.3), after rule 1.
    BoundExpression lowerCall(BoundExpression.Call call) {
        var function = call.function();
        if (Layouts.isCompound(function.returnType())) {
            throw notLowered(call);
        }
        var operands = new ScalarOperands();
        var parameterTypes = function.parameterTypes();
        for (var index = 0; index < parameterTypes.size(); index++) {
            addOperand(operands, call.arguments().get(index), parameterTypes.get(index));
        }
        var expansion = operands.toExpansion();
        if (!expansion.completes()) {
            return expansion.neverValue(call.type(), call.span());
        }
        return expansion.around(new BoundExpression.Call(function, expansion.scalars(), call.span()), call.span());
    }

    /// Returns whether a call of `call`'s function passes some argument as several scalars, or none.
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

    /// `let p = value;`: the declarations of the scalar locals, each with its scalar. A local's own scalars cannot
    /// be read by its initialiser, so storing each as it is evaluated is the same as storing them all at the end.
    private List<BoundStatement> lowerDeclaration(BoundStatement.VariableDeclaration declaration) {
        var value = expand(declaration.initializer());
        var statements = new ArrayList<>(value.prelude());
        if (value.completes()) {
            var targets = scalarsOf(declaration.variable());
            for (var index = 0; index < targets.size(); index++) {
                statements.add(new BoundStatement.VariableDeclaration(
                        targets.get(index), value.scalars().get(index), declaration.span()));
            }
        }
        return statements;
    }

    /// Stores the compound `value` in the scalar locals `targets` (rule 4): its prelude, then one scalar
    /// assignment, which reads every scalar before it writes any.
    private List<BoundStatement> assignWhole(List<LocalVariable> targets, BoundExpression value, SourceSpan span) {
        var expansion = expand(value);
        var statements = new ArrayList<>(expansion.prelude());
        if (expansion.completes()) {
            var places = new ArrayList<ScalarPlace>();
            for (var target : targets) {
                places.add(new ScalarPlace.LocalPlace(target));
            }
            statements.add(new BoundStatement.ScalarAssignment(places, expansion.scalars(), span));
        }
        return statements;
    }

    /// `hero.position.x = value;`: a store in the scalar locals of the field, a slice of the root's.
    private List<BoundStatement> lowerFieldStore(BoundStatement.FieldStore store) {
        var place = store.place();
        if (!(place.root() instanceof FieldPlace.PlaceRoot.LocalRoot(var root))) {
            throw notLowered(store);
        }
        var offset = 0;
        var type = root.type();
        for (var field : place.path()) {
            offset += fieldOffset(type, field);
            type = field.type();
        }
        var targets = scalarsOf(root).subList(offset, offset + scalarCount(type));
        if (Layouts.isCompound(type)) {
            return assignWhole(targets, store.value(), store.span());
        }
        var value = lowerer.lowerExpression(store.value());
        return List.of(
                completes(value)
                        ? new BoundStatement.Assignment(targets.getFirst(), value, store.span())
                        : asStatement(value, store.span()));
    }

    /// Returns `compound`, an expression of a compound type, taken apart.
    private Expansion expand(BoundExpression compound) {
        return switch (compound) {
            case BoundExpression.LocalRead read -> Expansion.of(readsOf(scalarsOf(read.variable()), read.span()));
            case BoundExpression.StructConstruction construction -> expandConstruction(construction);
            case BoundExpression.FieldRead read -> expandFieldRead(read);
            default -> throw notLowered(compound);
        };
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
            addOperand(operands, value.value(), field.type());
            for (var index = 0; index < count; index++) {
                positions.add(offset + index);
            }
        }
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        if (!impureScalarsKeepTheirOrder(operands.scalars(), positions)) {
            operands.storeImpureScalars();
        }
        var written = operands.toExpansion();
        var arranged = new BoundExpression[positions.size()];
        for (var index = 0; index < positions.size(); index++) {
            arranged[positions.get(index)] = written.scalars().get(index);
        }
        return new Expansion(written.prelude(), Arrays.asList(arranged), true);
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

    /// A field read: the slice of its target's scalars that the field takes. The target's other scalars are
    /// evaluated only for their effects: when one has an effect, every scalar that is not pure is first stored in a
    /// hidden local, in order (rule 1).
    private Expansion expandFieldRead(BoundExpression.FieldRead read) {
        var target = read.target();
        var operands = new ScalarOperands();
        operands.add(expand(target), scalarTypesOf(target.type()));
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        var from = fieldOffset(target.type(), read.field());
        var to = from + scalarCount(read.field().type());
        if (operands.hasEffectOutside(from, to)) {
            operands.storeImpureScalars();
        }
        return operands.toExpansion().slice(from, to);
    }

    /// `left == right` on compound values: the comparison of each pair of scalars, all evaluated, combined with an
    /// eager `&`, and negated for `!=` (rule 5). The comparisons read the two sides' scalars in turn, so when a
    /// scalar has an effect, every one that is not pure is first stored in a hidden local, in order (rule 1).
    private BoundExpression lowerEquality(BoundExpression.CompoundEquality equality) {
        var span = equality.span();
        var scalarTypes = scalarTypesOf(equality.left().type());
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
        var scalars = expansion.scalars();
        var count = scalarTypes.size();
        BoundExpression result = new BoundExpression.BooleanLiteral(true, span);
        for (var index = 0; index < count; index++) {
            var comparison = new BoundExpression.Binary(
                    equalityOf(scalarTypes.get(index)),
                    scalars.get(index),
                    scalars.get(count + index),
                    BuiltinType.BOOL,
                    span,
                    span);
            result = index == 0
                    ? comparison
                    : new BoundExpression.Binary(
                            BoundBinaryOperator.BOOL_EAGER_AND, result, comparison, BuiltinType.BOOL, span, span);
        }
        if (equality.negated()) {
            result = new BoundExpression.Unary(BoundUnaryOperator.BOOL_NOT, result, BuiltinType.BOOL, span, span);
        }
        return expansion.around(result, span);
    }

    /// Returns the `==` of a scalar of type `type`, as `docs/language/06-expressions.md` 6.3 defines it: IEEE for
    /// `f32`, content for `string`, identity for Java references.
    private static BoundBinaryOperator equalityOf(Type type) {
        if (type == BuiltinType.I32) {
            return BoundBinaryOperator.I32_EQUAL;
        }
        if (type == BuiltinType.BOOL) {
            return BoundBinaryOperator.BOOL_EQUAL;
        }
        if (type == BuiltinType.F32) {
            return BoundBinaryOperator.F32_EQUAL;
        }
        return stringOrReferenceEqualityOf(type);
    }

    private static BoundBinaryOperator stringOrReferenceEqualityOf(Type type) {
        if (type == BuiltinType.STRING) {
            return BoundBinaryOperator.STRING_EQUAL;
        }
        return type.equals(new NullableType(BuiltinType.STRING))
                ? BoundBinaryOperator.NULLABLE_STRING_EQUAL
                : BoundBinaryOperator.REFERENCE_EQUAL;
    }

    /// Adds `operand`, the value of a parameter or field of type `type`, to `operands`: its scalars when the type is
    /// compound, else its lowered value.
    private void addOperand(ScalarOperands operands, BoundExpression operand, Type type) {
        if (Layouts.isCompound(type)) {
            operands.add(expand(operand), scalarTypesOf(type));
        } else {
            operands.addScalar(lowerer.lowerExpression(operand), type);
        }
    }

    /// Returns the scalar locals of the compound local `compound`, made at the first call.
    private List<LocalVariable> scalarsOf(LocalVariable compound) {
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

    private static List<BoundExpression> readsOf(List<LocalVariable> locals, SourceSpan span) {
        var reads = new ArrayList<BoundExpression>();
        for (var local : locals) {
            reads.add(new BoundExpression.LocalRead(local, span));
        }
        return reads;
    }

    /// Returns the index of the first scalar of `field` in the layout of `type`, the struct that declares it.
    private int fieldOffset(Type type, FieldSymbol field) {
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

    /// Returns the error for a compound value this stage does not compile yet: a function's result, a module
    /// variable, or the value of a block or an `if`.
    private static IllegalStateException notLowered(Object node) {
        return new IllegalStateException("not lowered: " + node);
    }
}
