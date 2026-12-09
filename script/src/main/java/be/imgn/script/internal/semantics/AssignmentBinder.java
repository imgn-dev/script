package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement;
import org.jspecify.annotations.Nullable;

/// Binds assignments and compound assignments (design 3.3): the assignable places are a `var` local, a `var` module
/// variable, a global variable that is not read-only (design 3.2), and a writable field of a declared Java class
/// (milestone 3 design 4.1); the value must be assignable to the place's type (milestone 3 design 3.2).
///
/// A Java field is the boundary with Java, as an argument of a Java call is (milestone 3 design 4.5): the value of
/// a plain assignment to it may be a Java primitive value or an argument form, and is widened to the field's type
/// when no information is lost. A compound assignment applies a script operator to the field's value, so a field of
/// a Java primitive type that is not a script type, such as `long`, cannot have one (E0245, plan amendment 54).
final class AssignmentBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final JavaValueChecks javaValues;

    AssignmentBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.javaValues = new JavaValueChecks(context);
    }

    BoundStatement bind(Statement.Assignment assignment) {
        // A Java field's value need not be a script value: it is checked once the place is known.
        var value = context.withStackEmpty(
                context.stackEmpty() && keepsStackEmpty(assignment), () -> expressions.bind(assignment.value()));
        var target = resolveTarget(assignment.target());
        if (target == null) {
            context.requireValue(value);
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(assignment.span()), assignment.span());
        }
        var binaryOperator = assignment.operator().binaryOperator();
        if (binaryOperator == null) {
            return target.store(checkStoredValue(target, value), assignment.span());
        }
        return bindCompound(assignment, binaryOperator, target, context.requireValue(value));
    }

    /// Returns whether the value of `assignment` is evaluated with nothing of the assignment on the operand stack
    /// (milestone 3 design 6.3): only a plain assignment to a local is. A compound one reads the place first, and a
    /// store in a module or global variable or a Java field loads its cell or receiver first.
    private boolean keepsStackEmpty(Statement.Assignment assignment) {
        return assignment.operator().binaryOperator() == null
                && assignment.target() instanceof Expression.NameExpression name
                && context.scope().lookup(name.name()) instanceof LocalVariable;
    }

    /// Returns the value of a plain assignment to `target` as the place accepts it, or an erroneous expression after
    /// reporting why it does not: a Java field accepts what a Java parameter of its type does.
    private BoundExpression checkStoredValue(AssignmentTarget target, BoundExpression value) {
        if (target instanceof FieldTarget) {
            return javaValues.requireAccepted(javaValues.requireJavaValue(value), target.type());
        }
        return context.requireType(value, target.type());
    }

    /// Binds `target op= value`: the operator must apply to the place's value and `value`, and give the place's type.
    private BoundStatement bindCompound(
            Statement.Assignment assignment,
            BinaryOperator binaryOperator,
            AssignmentTarget target,
            BoundExpression value) {
        var targetType = target.operandType();
        if (targetType instanceof JavaPrimitiveType(var kind)) {
            context.report(
                    DiagnosticCode.JAVA_PRIMITIVE_VALUE,
                    assignment.target().span(),
                    kind.javaName(),
                    kind.conversionForms());
            return target.store(new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        var operator = targetType.isError() || value.type().isError()
                ? null
                : OperatorTable.resolveBinary(binaryOperator, targetType, value.type());
        var resultFits = operator != null && operator.resultType().equals(targetType);
        if (!resultFits && !targetType.isError() && !value.type().isError()) {
            context.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    assignment.operatorSpan(),
                    assignment.operator().text(),
                    targetType.displayName(),
                    value.type().displayName());
        }
        if (operator == null || !resultFits) {
            return target.store(new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        return target.compoundStore(operator.operator(), value, assignment.operatorSpan(), assignment.span());
    }

    /// Returns the variable `target` names if it can be assigned, or `null` after reporting why it cannot. The parser
    /// keeps only assignments whose target is a path: a name, or names separated by `.` (design 3.2).
    private @Nullable AssignmentTarget resolveTarget(Expression target) {
        return switch (target) {
            case Expression.NameExpression name -> resolveNameTarget(name);
            case Expression.MemberAccess access -> resolveMemberTarget(access);
            default -> throw new IllegalStateException("the parser kept an assignment to " + target);
        };
    }

    /// Returns the place `receiver.name` names if it can be assigned: a global variable of a namespace (plan
    /// amendment 23), or a field of a declared Java class (milestone 3 design 4.1). Anything else is reported.
    private @Nullable AssignmentTarget resolveMemberTarget(Expression.MemberAccess access) {
        var globalPaths = expressions.globalPaths();
        var namespace = globalPaths.namespacePath(access.receiver());
        if (namespace != null) {
            var place = globalPaths.resolveMemberTarget(namespace, access);
            return place == null ? null : new GlobalTarget(place);
        }
        var field = expressions.members().resolveFieldTarget(access);
        return field == null ? null : new FieldTarget(field);
    }

    /// Returns the variable the name `target` names if it can be assigned: a local, a module variable or a global
    /// variable, looked up in that order (design 3.1).
    private @Nullable AssignmentTarget resolveNameTarget(Expression.NameExpression target) {
        var symbol = context.scope().lookup(target.name());
        if (symbol instanceof LocalVariable variable) {
            return resolveLocal(variable, target);
        }
        if (symbol instanceof ModuleVariableSymbol variable) {
            return resolveModuleVariable(variable, target);
        }
        var globalPaths = expressions.globalPaths();
        if (context.reachesGlobalScope(target.name()) && globalPaths.names(target.name())) {
            var place = globalPaths.resolveTarget(target.name(), target.span());
            return place == null ? null : new GlobalTarget(place);
        }
        reportNotAVariable(symbol, target);
        return null;
    }

    /// A local can be assigned if it is a `var`.
    private @Nullable AssignmentTarget resolveLocal(LocalVariable variable, Expression.NameExpression target) {
        if (variable.kind() == LocalKind.VAR || variable.type().isError()) {
            return new LocalTarget(variable);
        }
        context.report(
                DiagnosticCode.NOT_ASSIGNABLE,
                target.span(),
                target.name(),
                variable.kind().description());
        return null;
    }

    /// A module variable can be assigned if it is a `var`, and, in top-level code, after its declaration.
    private @Nullable AssignmentTarget resolveModuleVariable(
            ModuleVariableSymbol variable, Expression.NameExpression target) {
        if (context.isUsedBeforeDeclaration(target.span(), variable.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, target.span(), target.name());
            return null;
        }
        if (variable.mutable() || variable.type().isError()) {
            return new ModuleVariableTarget(variable);
        }
        context.report(DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), LocalKind.LET.description());
        return null;
    }

    /// Reports why a name that is not a variable cannot be assigned: it is a constant, a function, a struct, a
    /// predeclared name, or unknown. An erroneous constant was reported already.
    private void reportNotAVariable(@Nullable Symbol symbol, Expression.NameExpression target) {
        var predeclared = PredeclaredNames.lookup(target.name());
        if (symbol instanceof ConstantSymbol constant) {
            if (!constant.type().isError()) {
                context.report(DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), "a constant");
            }
        } else if (symbol instanceof FunctionSymbol) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), NameKind.FUNCTION.description());
        } else if (symbol instanceof StructSymbol) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), ExpressionBinder.STRUCT_DESCRIPTION);
        } else if (predeclared == null) {
            context.report(DiagnosticCode.UNKNOWN_NAME, target.span(), target.name());
        } else if (!predeclared.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, target.span(), target.name());
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), NameKind.FUNCTION.description());
        } else {
            context.report(
                    DiagnosticCode.NOT_A_VALUE,
                    target.span(),
                    target.name(),
                    predeclared.kind().description());
        }
    }

    /// A place that an assignment stores into, and the statements that store into it.
    private sealed interface AssignmentTarget {

        /// Returns the type a value stored must be assignable to.
        Type type();

        /// Returns the type of the place's value as a compound assignment reads it: the left operand of its
        /// operator, whose result must have this type too.
        default Type operandType() {
            return type();
        }

        /// Returns `variable = value;`.
        BoundStatement store(BoundExpression value, SourceSpan span);

        /// Returns `variable op= value;`.
        BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span);
    }

    private record LocalTarget(LocalVariable variable) implements AssignmentTarget {

        @Override
        public Type type() {
            return variable.type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.Assignment(variable, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.CompoundAssignment(variable, operator, value, operatorSpan, span);
        }
    }

    private record GlobalTarget(GlobalPathResolver.GlobalPlace place) implements AssignmentTarget {

        @Override
        public Type type() {
            return place.signature().type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.GlobalVariableAssignment(place.path(), place.signature(), value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.GlobalVariableCompoundAssignment(
                    place.path(), place.signature(), operator, value, operatorSpan, span);
        }
    }

    /// A field is written with the parameter mapping and read with the result mapping (milestone 3 design 2.4). The
    /// two agree on every type that has an arithmetic or a concatenation operator (`i32`, `f32`, `string`), so the
    /// result of a compound assignment's operator is always assignable to the field.
    private record FieldTarget(JavaMemberBinder.JavaFieldPlace place) implements AssignmentTarget {

        @Override
        public Type type() {
            return JavaTypes.parameterType(place.field().type());
        }

        @Override
        public Type operandType() {
            return JavaTypes.resultType(place.field().type());
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.JavaFieldAssignment(place.field(), place.receiver(), value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.JavaFieldCompoundAssignment(
                    place.field(), place.receiver(), operator, value, operatorSpan, span);
        }
    }

    private record ModuleVariableTarget(ModuleVariableSymbol variable) implements AssignmentTarget {

        @Override
        public Type type() {
            return variable.type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.ModuleVariableAssignment(variable, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.ModuleVariableCompoundAssignment(variable, operator, value, operatorSpan, span);
        }
    }
}
