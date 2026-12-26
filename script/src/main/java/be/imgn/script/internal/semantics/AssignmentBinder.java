package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement;
import java.util.ArrayDeque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds assignments and compound assignments (design 3.3): the assignable places are a `var` local, a `var` module
/// variable, a global variable that is not read-only (design 3.2), a writable field of a declared Java class
/// (milestone 3 design 4.1), and a field of a struct held in a `var` local or module variable (milestone 4 design
/// 1.4); the value must be assignable to the place's type (milestone 3 design 3.2).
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
        // The place is resolved first, so that the value of a plain assignment is expected to be of its type
        // (milestone 4 design 3.4).
        var target = resolveTarget(assignment.target());
        var binaryOperator = assignment.operator().binaryOperator();
        var neverTarget = target != null && target.type() == NeverType.NEVER;
        var expected = target == null || binaryOperator != null || neverTarget ? null : target.type();
        // A Java field's value need not be a script value: it is checked once the place is known.
        var value = expressions.bind(assignment.value(), expected);
        if (target == null) {
            context.requireValue(value);
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(assignment.span()), assignment.span());
        }
        if (neverTarget) {
            // A variable of type `never` is declared by a statement that never completes, so no assignment to it
            // runs (milestone 4 design 3.5): only the value is checked.
            return new BoundStatement.ExpressionStatement(context.requireValue(value), assignment.span());
        }
        if (binaryOperator != null && !NeverOperands.isNever(value)) {
            return bindCompound(assignment, binaryOperator, target, context.requireValue(value));
        }
        // A compound assignment of a value of type `never` is one whose operator never runs (milestone 4 design 3.5):
        // the place is reached, then the value leaves, as in a plain assignment of that value.
        var stored = binaryOperator == null ? checkStoredValue(target, value) : value;
        return target.store(stored, assignment.span());
    }

    /// Binds `x = wait f(args);` (milestone 10 design 2.3) into `statements`, `inForVar` when in the body of a
    /// `for var` loop: the `wait`, then the store of the result of the child it joined. The place must be a `var`
    /// local and the assignment plain; any other place, and a compound assignment, is E0313, since the place's
    /// indices would be evaluated before the suspension.
    void bindResult(Statement.Assignment assignment, boolean inForVar, List<BoundStatement> statements) {
        var wait = requireNonNull(CoroutineBinder.waitIn(assignment.value()));
        var coroutines = expressions.coroutines();
        var target = resolveTarget(assignment.target());
        if (!(target instanceof LocalTarget local) || assignment.operator().binaryOperator() != null) {
            if (target != null) {
                coroutines.reportResultPlace(wait);
            }
            statements.add(CoroutineBinder.erroneous(assignment.span()));
            return;
        }
        var join = coroutines.bindResultWait(wait, inForVar);
        if (join == null) {
            statements.add(CoroutineBinder.erroneous(assignment.span()));
            return;
        }
        statements.add(join.suspension());
        statements.add(local.store(context.requireType(join.result(), local.type()), assignment.span()));
    }

    /// Returns the value of a plain assignment to `target` as the place accepts it, or an erroneous expression after
    /// reporting why it does not: a Java field accepts what a Java parameter of its type does.
    private BoundExpression checkStoredValue(AssignmentTarget target, BoundExpression value) {
        if (target instanceof JavaFieldTarget) {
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
        if (TypeSymbol.of(targetType) != null || TypeSymbol.of(value.type()) != null) {
            return bindStructCompound(assignment, binaryOperator, target, value);
        }
        var operator = targetType.isError() || value.type().isError()
                ? null
                : OperatorTable.resolveBinary(binaryOperator, targetType, value.type());
        var resultFits = operator != null && operator.resultType().equals(targetType);
        if (!resultFits && !targetType.isError() && !value.type().isError()) {
            OperatorTable.reportMismatch(
                    context, assignment.operatorSpan(), assignment.operator().text(), targetType, value.type());
        }
        if (operator == null || !resultFits) {
            return target.store(new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        return target.compoundStore(operator.operator(), value, assignment.operatorSpan(), assignment.span());
    }

    /// Binds `target op= value` where the place or the value is a struct or a sum type: `target = target op value`
    /// with the operator that one of their types defines (milestone 4 design 5), whose result must have the place's
    /// type (E0202 otherwise, as for an operator on scalars). The place is read through what it is reached
    /// by, evaluated once ([AssignmentTarget#operationStore]).
    private BoundStatement bindDefinedCompound(
            Statement.Assignment assignment,
            BinaryOperator binaryOperator,
            AssignmentTarget target,
            BoundExpression value) {
        var targetType = target.operandType();
        var called = OverloadableOperator.calledBy(binaryOperator);
        var lookup = called == null
                ? new OperatorResolver.Lookup(List.of(), false)
                : OperatorResolver.lookUp(called, List.of(targetType, value.type()));
        var erroneous = new BoundExpression.ErrorExpression(value.span());
        if (lookup.candidates().isEmpty() && lookup.malformed()) {
            return target.store(erroneous, assignment.span());
        }
        FunctionSymbol function = null;
        if (!lookup.candidates().isEmpty()) {
            var operationText = context.sourceText(assignment.target().span()) + " "
                    + assignment.operator().text() + " " + context.sourceText(value.span());
            function = expressions.operators().single(lookup, operationText, assignment.span());
            if (function != null) {
                context.recordSymbol(assignment.operatorSpan(), function);
            }
            if (function == null) {
                return target.store(erroneous, assignment.span());
            }
        }
        if (function == null || !fits(function.returnType(), target)) {
            reportMismatch(assignment, target, value);
            return target.store(erroneous, assignment.span());
        }
        var operator = function;
        return target.operationStore(
                read -> AssignmentTarget.operatorCall(operator, read, value, assignment.span()),
                assignment.target().span(),
                assignment.span());
    }

    /// Binds `target op= value` where the place or the value is a struct or a sum type: the operation the language
    /// defines on the built-in structs (milestone 4 design 6.1), or else the operator one of their types defines
    /// ([#bindDefinedCompound]). The result must have the place's type (E0202 otherwise).
    private BoundStatement bindStructCompound(
            Statement.Assignment assignment,
            BinaryOperator binaryOperator,
            AssignmentTarget target,
            BoundExpression value) {
        var vectorOperation = VectorOperators.resolveBinary(binaryOperator, target.operandType(), value.type());
        if (vectorOperation == null) {
            return bindDefinedCompound(assignment, binaryOperator, target, value);
        }
        if (!fits(vectorOperation.resultType(), target)) {
            reportMismatch(assignment, target, value);
            return target.store(new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        return target.operationStore(
                read -> vectorOperation.operationOf(read, value, assignment.span()),
                assignment.target().span(),
                assignment.span());
    }

    /// Reports that the operator of `assignment` does not apply to the value of `target` and `value`, or does not
    /// give the place's type (E0202).
    private void reportMismatch(Statement.Assignment assignment, AssignmentTarget target, BoundExpression value) {
        context.report(
                DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                assignment.operatorSpan(),
                assignment.operator().text(),
                target.operandType().displayName(),
                value.type().displayName());
    }

    /// Returns whether a result of type `resultType` can be stored back into `target`: it has the type the place
    /// is read with, and the place accepts it.
    private static boolean fits(Type resultType, AssignmentTarget target) {
        return resultType.equals(target.operandType()) && Assignability.isAssignable(resultType, target.type());
    }

    /// Returns the variable `target` names if it can be assigned, or `null` after reporting why it cannot. The parser
    /// keeps only assignments whose target is a place: a name followed by `.name` and `[index]` (design 3.2,
    /// milestone 5 design 1.4).
    private @Nullable AssignmentTarget resolveTarget(Expression target) {
        return switch (target) {
            case Expression.NameExpression name -> resolveNameTarget(name);
            case Expression.MemberAccess access -> resolveMemberTarget(access);
            case Expression.IndexExpression index -> resolveElementTarget(index, index);
            default -> throw new IllegalStateException("the parser kept an assignment to " + target);
        };
    }

    /// Returns the place `target` names, an element of a collection or a field of one (milestone 5 design 1.4),
    /// whose read `value` binds, if it can be changed; otherwise `null`, after reporting why it cannot.
    private @Nullable AssignmentTarget resolveElementTarget(Expression target, Expression value) {
        var read = expressions.bindValue(value);
        if (read.type().isError()) {
            return null;
        }
        var place = expressions.collections().placeOf(read, target, CollectionBinder.Change.assignment());
        return place == null ? null : new ElementTarget(place, target.span());
    }

    /// Returns whether `target`, the receiver of a field an assignment writes, reaches an element of a collection.
    private static boolean throughElement(Expression target) {
        var current = target;
        while (current instanceof Expression.MemberAccess access) {
            current = access.receiver();
        }
        return current instanceof Expression.IndexExpression;
    }

    /// Returns the place `receiver.name` names if it can be assigned: a global variable of a namespace (plan
    /// amendment 23), or a field of a declared Java class (milestone 3 design 4.1). Anything else is reported.
    private @Nullable AssignmentTarget resolveMemberTarget(Expression.MemberAccess access) {
        if (throughElement(access)) {
            return resolveElementTarget(access, access);
        }
        var export = context.exportNamedBy(access);
        if (export != null) {
            reportImportedTarget(export, access);
            return null;
        }
        var globalPaths = expressions.globalPaths();
        var namespace = globalPaths.namespacePath(access.receiver());
        if (namespace != null) {
            var place = globalPaths.resolveMemberTarget(namespace, access);
            return place == null ? null : new GlobalTarget(place);
        }
        return switch (expressions.members().resolveFieldTarget(access)) {
            case null -> null;
            case MemberResolver.FieldTarget.JavaField field -> new JavaFieldTarget(field.place());
            case MemberResolver.FieldTarget.StructField field
            when ofAlias(field) ->
                // The fields of an alias are those of the element it is: written in place (milestone 5 design 5.2).
                resolveElementTarget(access, access);
            case MemberResolver.FieldTarget.StructField field -> resolveStructField(field, access);
        };
    }

    /// Returns whether `target` is a field of a `for var` alias, through any depth of struct fields.
    private static boolean ofAlias(MemberResolver.FieldTarget.StructField target) {
        var root = target.receiver();
        while (root instanceof BoundExpression.FieldRead read) {
            root = read.target();
        }
        return root instanceof BoundExpression.LocalRead read && read.variable().kind() == LocalKind.ALIAS;
    }

    /// Returns the field of a struct that `access` names if it can be assigned: the struct is a `var` local, a
    /// module `var` or a global variable that is not read-only, through any depth of struct fields (milestone 4
    /// design 1.4). Otherwise reports the place and why its root cannot be assigned: `cannot assign to 'p.x'
    /// because 'p' is a 'let' variable`; for a read-only global variable, that the place is read-only (E0240);
    /// for a struct that a Java field read gives, that only the whole value can be assigned (E0263). An
    /// assignment's target is a path, so no Java call can be its root.
    private @Nullable AssignmentTarget resolveStructField(
            MemberResolver.FieldTarget.StructField target, Expression.MemberAccess access) {
        var path = new ArrayDeque<FieldSymbol>();
        path.addFirst(target.field());
        var root = target.receiver();
        while (root instanceof BoundExpression.FieldRead read) {
            path.addFirst(read.field());
            root = read.target();
        }
        var read = new BoundExpression.FieldRead(target.receiver(), target.field(), access.span());
        var placeRoot = placeRootOf(root);
        if (placeRoot != null) {
            return new StructFieldTarget(new FieldPlace(placeRoot, List.copyOf(path)), read);
        }
        reportNotAFieldPlace(root, access);
        return null;
    }

    /// Reports why the field `access` names of the value `root` reads cannot be assigned.
    private void reportNotAFieldPlace(BoundExpression root, Expression.MemberAccess access) {
        switch (root) {
            case BoundExpression.GlobalVariableRead global
            when global.signature().readOnly() ->
                context.reportReadOnly(access.span(), ExpressionBinder.pathText(access));
            case BoundExpression.ModuleVariableRead imported
            when imported.variable().importedFrom() != null -> {
                var owner = requireNonNull(imported.variable().importedFrom());
                context.reportOtherModules(access.span(), ExpressionBinder.pathText(access), owner);
            }
            case BoundExpression.JavaFieldRead _ ->
                // A struct read from Java is a copy of a record: writing a field of it would change nothing in Java.
                context.report(
                        DiagnosticCode.FIELD_OF_JAVA_STRUCT_ASSIGNED,
                        access.span(),
                        root.type().displayName());
            default ->
                context.report(
                        DiagnosticCode.NOT_ASSIGNABLE,
                        access.span(),
                        "assign to",
                        ExpressionBinder.pathText(access),
                        whyNotAPlaceRoot(root));
        }
    }

    /// Reports why `export`, which an assignment names through its module as `access`, cannot be assigned: no
    /// module changes another's variable (E0240, milestone 6 design 6.1), and the other exports are no
    /// variables. An erroneous export was reported already.
    private void reportImportedTarget(Symbol export, Expression.MemberAccess access) {
        var written = ExpressionBinder.pathText(access);
        switch (export) {
            case ModuleVariableSymbol variable ->
                context.reportOtherModules(access.span(), written, requireNonNull(variable.importedFrom()));
            case ConstantSymbol constant when constant.type().isError() -> {
                // Reported where the export was looked up.
            }
            default -> reportNotAVariable(export, new Expression.NameExpression(written, access.span()));
        }
    }

    /// Returns the root of a field place that `root` reads, or `null` if it reads no variable that can be assigned.
    private static FieldPlace.@Nullable PlaceRoot placeRootOf(BoundExpression root) {
        if (root instanceof BoundExpression.LocalRead read && read.variable().kind() == LocalKind.VAR) {
            return new FieldPlace.PlaceRoot.LocalRoot(read.variable());
        }
        if (root instanceof BoundExpression.ModuleVariableRead read
                && read.variable().assignable()) {
            return new FieldPlace.PlaceRoot.ModuleVariableRoot(read.variable());
        }
        if (root instanceof BoundExpression.GlobalVariableRead read
                && !read.signature().readOnly()) {
            return new FieldPlace.PlaceRoot.GlobalVariableRoot(read.path(), read.signature());
        }
        return null;
    }

    /// Returns why the fields of the value `root` cannot be assigned, as E0216 ends: `'p' is a 'let' variable`.
    private static String whyNotAPlaceRoot(BoundExpression root) {
        return switch (root) {
            case BoundExpression.LocalRead read ->
                quoted(read.variable().name()) + " is " + read.variable().kind().description();
            case BoundExpression.ModuleVariableRead read ->
                quoted(read.variable().name()) + " is " + LocalKind.LET.description();
            default -> "it is not a variable";
        };
    }

    private static String quoted(String name) {
        return "'" + name + "'";
    }

    /// Returns the variable the name `target` names if it can be assigned: a local, a module variable or a global
    /// variable, looked up in that order (design 3.1).
    private @Nullable AssignmentTarget resolveNameTarget(Expression.NameExpression target) {
        var symbol = context.scope().resolve(target.name(), target.span());
        context.recordName(target.name(), target.span());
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

    /// A local can be assigned if it is a `var`, or a `for var` alias, whose element is the place (milestone 5
    /// design 3.1 rule 2).
    private @Nullable AssignmentTarget resolveLocal(LocalVariable variable, Expression.NameExpression target) {
        if (variable.kind() == LocalKind.VAR || variable.type().isError()) {
            return new LocalTarget(variable);
        }
        if (variable.kind() == LocalKind.ALIAS) {
            var place = new ElementPlace(new FieldPlace.PlaceRoot.LocalRoot(variable), List.of(), variable.type());
            return new ElementTarget(place, target.span());
        }
        context.reportNotAssignable(
                target.span(), target.name(), variable.kind().description());
        return null;
    }

    /// A module variable can be assigned if it is a `var`, and, in top-level code, after its declaration.
    private @Nullable AssignmentTarget resolveModuleVariable(
            ModuleVariableSymbol variable, Expression.NameExpression target) {
        var owner = variable.importedFrom();
        if (owner != null) {
            context.reportOtherModules(target.span(), target.name(), owner);
            return null;
        }
        if (context.isUsedBeforeDeclaration(target.span(), variable.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, target.span(), target.name());
            return null;
        }
        if (variable.mutable() || variable.type().isError()) {
            return new ModuleVariableTarget(variable);
        }
        context.reportNotAssignable(target.span(), target.name(), LocalKind.LET.description());
        return null;
    }

    /// Reports why a name that is not a variable cannot be assigned: it is a constant, a function, a type, a
    /// module, a predeclared name, or unknown. An erroneous constant was reported already.
    private void reportNotAVariable(@Nullable Symbol symbol, Expression.NameExpression target) {
        var predeclared = PredeclaredNames.lookup(target.name());
        if (symbol instanceof ConstantSymbol constant) {
            if (!constant.type().isError()) {
                context.reportNotAssignable(target.span(), target.name(), "a constant");
            }
        } else if (symbol instanceof FunctionSymbol) {
            context.reportNotAssignable(target.span(), target.name(), NameKind.FUNCTION.description());
        } else if (symbol instanceof TypeSymbol type) {
            context.reportNotAssignable(target.span(), target.name(), type.description());
        } else if (symbol instanceof ModuleSymbol) {
            context.reportNotAssignable(target.span(), target.name(), ExpressionBinder.MODULE_DESCRIPTION);
        } else if (predeclared == null) {
            context.reportUnknown(DiagnosticCode.UNKNOWN_NAME, target.span(), target.name());
        } else if (context.reportedUnavailable(predeclared, target.span())) {
            return;
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.reportNotAssignable(target.span(), target.name(), NameKind.FUNCTION.description());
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

        /// Returns `variable = variable op value;`, where `operation` gives `variable op value` from the read of the
        /// place: a call of an operator definition of a struct or sum type (milestone 4 design 5), or an
        /// operation of the built-in structs (design 6.1). What the place is reached through is evaluated once,
        /// then the place, written at `placeSpan`, is read, then the value is evaluated.
        BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span);

        /// Returns `read op value`, a call of `operator`.
        static BoundExpression operatorCall(
                FunctionSymbol operator, BoundExpression read, BoundExpression value, SourceSpan span) {
            return new BoundExpression.OperatorCall(operator, read, value, false, false, operator.returnType(), span);
        }
    }

    /// The operation of a compound assignment on a struct or sum type, given the read of its place.
    @FunctionalInterface
    private interface PlaceOperation {

        /// Returns the operation on `read`, the place's value, and the assigned value.
        BoundExpression applyTo(BoundExpression read);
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

        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var read = new BoundExpression.LocalRead(variable, placeSpan);
            var call = operation.applyTo(read);
            return new BoundStatement.Assignment(variable, call, span);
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

        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var read = new BoundExpression.GlobalVariableRead(place.path(), place.signature(), placeSpan);
            var call = operation.applyTo(read);
            return new BoundStatement.GlobalVariableAssignment(place.path(), place.signature(), call, span);
        }
    }

    /// A field is written with the parameter mapping and read with the result mapping (milestone 3 design 2.4). The
    /// two agree on every type that has an arithmetic or a concatenation operator (`i32`, `f32`, `string`), so the
    /// result of a compound assignment's operator is always assignable to the field.
    private record JavaFieldTarget(JavaMemberBinder.JavaFieldPlace place) implements AssignmentTarget {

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

        /// A field of an object is read and written through a hidden variable that holds the object, evaluated
        /// once: `{ receiver = r; receiver.f = receiver.f op value; }`.
        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var field = place.field();
            var receiver = place.receiver();
            if (receiver == null) {
                var read = new BoundExpression.JavaFieldRead(field, null, placeSpan);
                var call = operation.applyTo(read);
                return new BoundStatement.JavaFieldAssignment(field, null, call, span);
            }
            var hidden = new LocalVariable("receiver", receiver.type(), LocalKind.HIDDEN, receiver.span());
            var hiddenRead = new BoundExpression.LocalRead(hidden, receiver.span());
            var read = new BoundExpression.JavaFieldRead(field, hiddenRead, placeSpan);
            var call = operation.applyTo(read);
            var store = new BoundStatement.JavaFieldAssignment(field, hiddenRead, call, span);
            var statements = List.<BoundStatement>of(
                    new BoundStatement.VariableDeclaration(hidden, receiver, receiver.span()), store);
            return new BoundStatement.BlockStatement(new BoundBlock(statements, null, store.completesNormally(), span));
        }
    }

    /// An element of a collection, or a field of one, at any depth (milestone 5 design 1.4). A compound assignment
    /// stores the operation on the place's current value, which [BoundExpression.PlaceValue] reads.
    private record ElementTarget(ElementPlace place, SourceSpan placeSpan) implements AssignmentTarget {

        @Override
        public Type type() {
            return place.type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.ElementStore(place, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            var current = new BoundExpression.PlaceValue(type(), placeSpan);
            var operation = new BoundExpression.Binary(operator, current, value, type(), operatorSpan, span);
            return new BoundStatement.ElementStore(place, operation, span);
        }

        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var current = new BoundExpression.PlaceValue(type(), placeSpan);
            return new BoundStatement.ElementStore(place, operation.applyTo(current), span);
        }
    }

    /// A field of a struct variable. A compound assignment stores the operation on the field's value, read by
    /// `read`.
    private record StructFieldTarget(FieldPlace place, BoundExpression.FieldRead read) implements AssignmentTarget {

        @Override
        public Type type() {
            return place.field().type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.FieldStore(place, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            var operation = new BoundExpression.Binary(operator, read, value, type(), operatorSpan, span);
            return new BoundStatement.FieldStore(place, operation, span);
        }

        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var call = operation.applyTo(read);
            return new BoundStatement.FieldStore(place, call, span);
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

        @Override
        public BoundStatement operationStore(PlaceOperation operation, SourceSpan placeSpan, SourceSpan span) {
            var read = new BoundExpression.ModuleVariableRead(variable, placeSpan);
            var call = operation.applyTo(read);
            return new BoundStatement.ModuleVariableAssignment(variable, call, span);
        }
    }
}
