package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.ClassModel;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.TypeSyntax;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds the uses of the visible members of declared Java classes (milestone 3 design 4.1): `new Type(arguments)`,
/// the methods and fields of a value of a declared class type, and the static methods and fields of a class named
/// as the receiver; and fields as the places of assignments.
///
/// A member is looked up in the model of the receiver's static type, which lists each member with the declared
/// class that declares it, the owner of the generated reference (design 7.1). A member of a nullable value is
/// reported (E0243), as are a static member through a value and an instance member through the class (E0252), a
/// member the class does not have (E0230), and a class that cannot be constructed (E0251). A field assigned must be
/// writable: not `final` (E0216) nor read-only (E0240). The overload a call means is chosen, and its arguments
/// checked, by [JavaCallArguments].
final class JavaMemberBinder {

    private static final String STATIC = "a static";
    private static final String INSTANCE = "an instance";

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final JavaCallArguments callArguments;

    JavaMemberBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.callArguments = new JavaCallArguments(context, expressions);
    }

    /// Returns whether the members of a value of `type` are Java members bound here: a declared class type, or a
    /// nullable type, whose members cannot be used before the value is checked.
    static boolean handles(Type type) {
        return type instanceof JavaClassType || type instanceof NullableType;
    }

    /// Binds `new Type(arguments)`: a call of a visible constructor of the declared class `Type`.
    BoundExpression bindNew(Expression.NewExpression expression) {
        var type = context.resolveType(TypeSyntax.Named.of(expression.typeName(), expression.typeSpan()));
        var candidates = type instanceof JavaClassType(var newClass)
                ? context.javaClasses().model(newClass).constructors()
                : List.<JavaMethod>of();
        var arguments = bindArguments(expression.arguments(), candidates);
        if (type.isError()) {
            return new BoundExpression.ErrorExpression(expression.span());
        }
        if (!(type instanceof JavaClassType(var declaredClass))) {
            var reason = type instanceof StructType
                    ? "it is a struct; write '" + type.displayName() + " { ... }'"
                    : "it is not a Java class";
            context.report(DiagnosticCode.NOT_CONSTRUCTIBLE, expression.typeSpan(), type.displayName(), reason);
            return new BoundExpression.ErrorExpression(expression.span());
        }
        var model = context.javaClasses().model(declaredClass);
        var constructors = model.constructors();
        if (constructors.isEmpty()) {
            var reason = whyNotConstructible(declaredClass.javaClass());
            context.report(DiagnosticCode.NOT_CONSTRUCTIBLE, expression.typeSpan(), declaredClass.scriptName(), reason);
            return new BoundExpression.ErrorExpression(expression.span());
        }
        var name = "new " + declaredClass.scriptName();
        var selected = callArguments.select(name, constructors, arguments, expression.span());
        return selected == null
                ? new BoundExpression.ErrorExpression(expression.span())
                : new BoundExpression.JavaNew(
                        selected.method(),
                        selected.arguments(),
                        mappingOf(selected.method(), model),
                        expression.span());
    }

    /// Binds `receiver.name` used as a value, where the receiver is of a declared class or nullable type: the read
    /// of an instance field.
    BoundExpression bindInstanceMember(BoundExpression receiver, Expression.MemberAccess access) {
        var model = modelOf(receiver, access);
        if (model == null) {
            return new BoundExpression.ErrorExpression(access.span());
        }
        var field = model.field(access.name()).orElse(null);
        if (field != null && !field.isStatic()) {
            context.recordJavaMember(access.nameSpan(), field);
            return new BoundExpression.JavaFieldRead(field, receiver, access.span());
        }
        reportNotInstanceField(
                model,
                receiver.type().displayName(),
                access,
                () -> context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name()));
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds `receiver.name(arguments)`, where the receiver is of a declared class or nullable type: the call of an
    /// instance method. The receiver is already bound; the arguments are bound here, after it.
    BoundExpression bindInstanceCall(
            BoundExpression receiver, Expression.MemberAccess access, Expression.CallExpression call) {
        var model = modelOf(receiver, access);
        var candidates = model == null ? List.<JavaMethod>of() : model.instanceMethods(access.name());
        var arguments = bindArguments(call.arguments(), candidates);
        if (model == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (candidates.isEmpty()) {
            var statics = model.staticMethods(access.name());
            if (!statics.isEmpty()) {
                reportStaticThroughValue(statics.getFirst(), access);
            } else {
                reportNotCallable(model, receiver.type().displayName(), access);
            }
            return new BoundExpression.ErrorExpression(call.span());
        }
        var selected = callArguments.select(access.name(), candidates, arguments, call.span());
        context.recordJavaMember(access.nameSpan(), selected == null ? candidates.getFirst() : selected.method());
        return selected == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.JavaCall(
                        selected.method(),
                        receiver,
                        selected.arguments(),
                        mappingOf(selected.method(), model),
                        access.nameSpan(),
                        call.span());
    }

    /// Binds `Type.name` used as a value, where `Type` names the declared class `declaredClass`: the read of a
    /// static field.
    BoundExpression bindStaticMember(DeclaredClass declaredClass, Expression.MemberAccess access) {
        context.recordClassMembers(access.nameSpan(), declaredClass);
        var model = context.javaClasses().model(declaredClass);
        var field = model.field(access.name()).orElse(null);
        if (field != null && field.isStatic()) {
            context.recordJavaMember(access.nameSpan(), field);
            return new BoundExpression.JavaFieldRead(field, null, access.span());
        }
        var qualifiedName = declaredClass.scriptName() + "." + access.name();
        reportNotStaticField(
                model,
                declaredClass,
                access,
                () -> context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), qualifiedName));
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds `Type.name(arguments)`, where `Type` names the declared class `declaredClass`: the call of a static
    /// method.
    BoundExpression bindStaticCall(
            DeclaredClass declaredClass, Expression.MemberAccess access, Expression.CallExpression call) {
        context.recordClassMembers(access.nameSpan(), declaredClass);
        var model = context.javaClasses().model(declaredClass);
        var candidates = model.staticMethods(access.name());
        var arguments = bindArguments(call.arguments(), candidates);
        if (candidates.isEmpty()) {
            if (!model.instanceMethods(access.name()).isEmpty()) {
                reportInstanceThroughClass(declaredClass, access);
            } else {
                reportNotCallable(model, declaredClass.scriptName(), access);
            }
            return new BoundExpression.ErrorExpression(call.span());
        }
        var selected = callArguments.select(access.name(), candidates, arguments, call.span());
        context.recordJavaMember(access.nameSpan(), selected == null ? candidates.getFirst() : selected.method());
        return selected == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.JavaCall(
                        selected.method(),
                        null,
                        selected.arguments(),
                        mappingOf(
                                selected.method(),
                                context.javaClasses().model(selected.method().declaringClass())),
                        access.nameSpan(),
                        call.span());
    }

    /// Returns the instance field `access` names on `receiver`, a value of a declared class or nullable type, as the
    /// place of an assignment (design 4.1), or `null` after reporting why it cannot be assigned.
    @Nullable
    JavaFieldPlace resolveInstanceFieldTarget(BoundExpression receiver, Expression.MemberAccess access) {
        var model = modelOf(receiver, access);
        if (model == null) {
            return null;
        }
        var receiverName = receiver.type().displayName();
        var field = model.field(access.name()).orElse(null);
        if (field != null && !field.isStatic()) {
            context.recordJavaMember(access.nameSpan(), field);
            return placeOf(field, receiver, receiverName, access);
        }
        reportNotInstanceField(model, receiverName, access, () -> reportMethodAssigned(receiverName, access));
        return null;
    }

    /// Returns the static field `access` names on the declared class `declaredClass`, named as the receiver, as the
    /// place of an assignment (design 4.1), or `null` after reporting why it cannot be assigned.
    @Nullable
    JavaFieldPlace resolveStaticFieldTarget(DeclaredClass declaredClass, Expression.MemberAccess access) {
        context.recordClassMembers(access.nameSpan(), declaredClass);
        var model = context.javaClasses().model(declaredClass);
        var field = model.field(access.name()).orElse(null);
        if (field != null && field.isStatic()) {
            context.recordJavaMember(access.nameSpan(), field);
            return placeOf(field, null, declaredClass.scriptName(), access);
        }
        reportNotStaticField(
                model, declaredClass, access, () -> reportMethodAssigned(declaredClass.scriptName(), access));
        return null;
    }

    /// Returns `field` as a place, or `null` after reporting that it is `final` (E0216) or read-only (E0240, plan
    /// amendment 13). The diagnostics name it `Type.field`, `Type` being the receiver's type or class.
    private @Nullable JavaFieldPlace placeOf(
            JavaField field, @Nullable BoundExpression receiver, String receiverName, Expression.MemberAccess access) {
        var name = receiverName + "." + field.name();
        if (field.writable()) {
            return new JavaFieldPlace(field, receiver);
        }
        if (field.writability() == JavaField.Writability.FINAL) {
            context.reportNotAssignable(access.span(), name, "final");
        } else {
            context.reportReadOnly(access.span(), name);
        }
        return null;
    }

    /// Reports why `access`, through a value of a declared class whose model is `model`, names no instance field:
    /// it names a static member (E0252), a method (`reportMethod`), or nothing (E0230).
    private void reportNotInstanceField(
            ClassModel model, String receiverName, Expression.MemberAccess access, Runnable reportMethod) {
        var staticField = model.field(access.name()).orElse(null);
        var statics = model.staticMethods(access.name());
        if (staticField != null) {
            reportStaticThroughValue(staticField, access);
        } else if (!model.instanceMethods(access.name()).isEmpty()) {
            reportMethod.run();
        } else if (!statics.isEmpty()) {
            reportStaticThroughValue(statics.getFirst(), access);
        } else {
            reportNotFound(receiverName, access);
        }
    }

    /// Reports why `access`, through the declared class `declaredClass` named as the receiver, whose model is
    /// `model`, names no static field: it names a static method (`reportMethod`), an instance member (E0252), or
    /// nothing (E0230).
    private void reportNotStaticField(
            ClassModel model, DeclaredClass declaredClass, Expression.MemberAccess access, Runnable reportMethod) {
        var instanceField = model.field(access.name()).isPresent();
        if (!model.staticMethods(access.name()).isEmpty()) {
            reportMethod.run();
        } else if (instanceField || !model.instanceMethods(access.name()).isEmpty()) {
            reportInstanceThroughClass(declaredClass, access);
        } else {
            reportNotFound(declaredClass.scriptName(), access);
        }
    }

    private void reportMethodAssigned(String receiverName, Expression.MemberAccess access) {
        var name = receiverName + "." + access.name();
        context.reportNotAssignable(access.span(), name, "a method");
    }

    /// Returns the model of the receiver's class, or `null` after reporting that the receiver may be `null`
    /// (E0243), or silently for an erroneous receiver.
    private @Nullable ClassModel modelOf(BoundExpression receiver, Expression.MemberAccess access) {
        return switch (receiver.type()) {
            case JavaClassType(var declaredClass) -> context.javaClasses().model(declaredClass);
            case NullableType nullable -> {
                context.report(
                        DiagnosticCode.NULLABLE_RECEIVER, access.receiver().span(), nullable.displayName());
                yield null;
            }
            default -> null;
        };
    }

    /// Returns the linkage constant of the exception mapping of `member`, seen through the class of `model` (the
    /// receiver's class, or the class that declares a static method or a constructor), or `null` if it maps none.
    private static @Nullable MappingConstant mappingOf(JavaMethod member, ClassModel model) {
        return member.exceptionMapping() == null ? null : MappedCalls.constantOf(member, model);
    }

    /// Reports a member that cannot be called: a field, whose value cannot be called (E0208), or nothing (E0230).
    private void reportNotCallable(ClassModel model, String receiverName, Expression.MemberAccess access) {
        var field = model.field(access.name()).orElse(null);
        if (field == null) {
            reportNotFound(receiverName, access);
        } else {
            var fieldType = JavaTypes.resultType(field.type());
            context.report(DiagnosticCode.NOT_CALLABLE, access.span(), fieldType.displayName());
        }
    }

    private void reportNotFound(String receiverName, Expression.MemberAccess access) {
        context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), receiverName, access.name());
    }

    private void reportStaticThroughValue(JavaMember member, Expression.MemberAccess access) {
        var through = "the class '" + member.declaringClass().scriptName() + "'";
        context.report(DiagnosticCode.WRONG_MEMBER_KIND, access.nameSpan(), access.name(), STATIC, through);
    }

    private void reportInstanceThroughClass(DeclaredClass declaredClass, Expression.MemberAccess access) {
        var through = "a value of type '" + declaredClass.scriptName() + "'";
        context.report(DiagnosticCode.WRONG_MEMBER_KIND, access.nameSpan(), access.name(), INSTANCE, through);
    }

    /// Returns why the declared class `javaClass`, which has no visible constructor, cannot be constructed.
    private static String whyNotConstructible(Class<?> javaClass) {
        if (javaClass.isInterface()) {
            return "it is an interface";
        }
        return Modifier.isAbstract(javaClass.getModifiers()) ? "it is abstract" : "it has no visible constructor";
    }

    /// Binds the arguments of a call of one of `candidates`, which need not be script values (design 4.5), each
    /// where the type [JavaCallArguments#expectedTypes] gives is expected (milestone 4 design 3.4).
    private List<BoundExpression> bindArguments(List<Expression> arguments, List<JavaMethod> candidates) {
        var expectedTypes = JavaCallArguments.expectedTypes(candidates, arguments.size());
        var bound = new ArrayList<BoundExpression>();
        for (var index = 0; index < arguments.size(); index++) {
            bound.add(expressions.bindJavaValue(arguments.get(index), expectedTypes.get(index)));
        }
        return bound;
    }

    /// A writable Java field as the place of an assignment.
    ///
    /// @param field the field
    /// @param receiver the object whose field it is, or `null` for a static field
    record JavaFieldPlace(JavaField field, @Nullable BoundExpression receiver) {}
}
