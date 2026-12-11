package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Selects the Java method or constructor a call names among its visible candidates, and checks the call's arguments
/// against it (milestone 3 plan, amendment 21).
///
/// A name with one candidate, or with one candidate of the call's arity, is checked as a function of the module is:
/// the argument count (E0204), then each argument's type (E0210), `null` into a non-null parameter included. A
/// name with several candidates of that arity is resolved by [OverloadResolver] (design 4.2): no applicable
/// candidate is E0238, which lists the argument types, and several maximally specific ones are E0244, which names
/// two of them with their Java parameter types. Candidates come in the model's order, sorted by descriptor.
///
/// The arguments are bound without requiring a script value: a Java primitive value directly from a Java call, field
/// read or argument form is a valid argument (design 4.5). They are bound where the parameter's type is expected
/// when every candidate of the call's arity agrees on it ([#expectedTypes], milestone 4 design 3.4), so that
/// `probe.aim(None)` has a type. [JavaValueChecks] checks each against its parameter, and inserts the implicit
/// widenings and the boundary conversions of a struct to `Some` into the arguments of the selected candidate.
final class JavaCallArguments {

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final JavaValueChecks values;

    JavaCallArguments(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.values = new JavaValueChecks(context);
    }

    /// Returns the candidate the call of `name` with `arguments` selects, with its checked arguments, or `null`
    /// after reporting why none applies (silently if an argument is erroneous and several candidates remain). The
    /// arguments are bound with [ExpressionBinder#bindJavaValue(be.imgn.script.internal.syntax.Expression, Type)].
    @Nullable
    Selected select(String name, List<JavaMethod> candidates, List<BoundExpression> arguments, SourceSpan span) {
        var sameArity = candidates.stream()
                .filter(candidate -> candidate.parameters().size() == arguments.size())
                .toList();
        JavaMethod only = null;
        if (candidates.size() == 1) {
            only = candidates.getFirst();
        } else if (sameArity.size() == 1) {
            only = sameArity.getFirst();
        }
        if (only != null) {
            var checked = checkArguments(name, only, arguments, span);
            return checked == null ? null : new Selected(only, checked);
        }
        return resolveOverload(name, sameArity, arguments, span);
    }

    /// Returns the type expected of each of the `argumentCount` arguments of a call of one of `candidates`
    /// (milestone 4 design 3.4): the script type of its parameter when every candidate with that many parameters
    /// has the same one at its position, else `null`, as for every argument when no candidate has that many.
    static List<@Nullable Type> expectedTypes(List<JavaMethod> candidates, int argumentCount) {
        var expected = new ArrayList<@Nullable Type>();
        for (var index = 0; index < argumentCount; index++) {
            expected.add(sharedParameterType(candidates, argumentCount, index));
        }
        return expected;
    }

    /// Returns the script type of the parameter at `index` shared by every candidate with `parameterCount`
    /// parameters, or `null` if they differ there or there is no such candidate.
    private static @Nullable Type sharedParameterType(List<JavaMethod> candidates, int parameterCount, int index) {
        Type shared = null;
        for (var candidate : candidates) {
            var parameters = candidate.parameters();
            if (parameters.size() == parameterCount) {
                var type = JavaTypes.parameterType(parameters.get(index));
                if (shared != null && !shared.equals(type)) {
                    return null;
                }
                shared = type;
            }
        }
        return shared;
    }

    /// Checks `arguments` against the parameters of `method`, the only candidate: their count, then each one's type.
    /// Returns the checked arguments, widened where needed, or `null` after reporting a wrong count.
    private @Nullable List<BoundExpression> checkArguments(
            String name, JavaMethod method, List<BoundExpression> arguments, SourceSpan span) {
        var parameterTypes = parameterTypes(method);
        if (arguments.size() != parameterTypes.size()) {
            expressions.reportArgumentCount(name, parameterTypes.size(), arguments.size(), span);
            return null;
        }
        return accepted(arguments, parameterTypes);
    }

    /// Returns each argument as its parameter accepts it: widened where needed, erroneous where reported.
    private List<BoundExpression> accepted(List<BoundExpression> arguments, List<Type> parameterTypes) {
        var accepted = new ArrayList<BoundExpression>();
        for (var index = 0; index < arguments.size(); index++) {
            accepted.add(values.requireAccepted(arguments.get(index), parameterTypes.get(index)));
        }
        return accepted;
    }

    /// Returns the candidate [OverloadResolver] chooses, with its arguments widened where needed, or `null` after
    /// reporting that none applies or that the call is ambiguous. An erroneous argument makes the call fail
    /// silently.
    private @Nullable Selected resolveOverload(
            String name, List<JavaMethod> candidates, List<BoundExpression> arguments, SourceSpan span) {
        var argumentTypes = arguments.stream().map(BoundExpression::type).toList();
        if (argumentTypes.stream().anyMatch(Type::isError)) {
            return null;
        }
        return switch (OverloadResolver.resolve(candidates, argumentTypes, context.javaClasses())) {
            case OverloadResolver.Resolution.Resolved(var method) ->
                new Selected(method, accepted(arguments, parameterTypes(method)));
            case OverloadResolver.Resolution.NoneApplicable _ -> {
                context.report(DiagnosticCode.NO_MATCHING_FORM, span, name, listed(argumentTypes));
                yield null;
            }
            case OverloadResolver.Resolution.Ambiguous(var first, var second) -> {
                context.report(
                        DiagnosticCode.AMBIGUOUS_CALL, span, name, describe(name, first), describe(name, second));
                yield null;
            }
        };
    }

    /// Returns the argument types as E0238 lists them: `'i32', 'string'`.
    private static String listed(List<Type> argumentTypes) {
        var listed = new StringJoiner(", ");
        for (var type : argumentTypes) {
            listed.add("'" + type.displayName() + "'");
        }
        return listed.toString();
    }

    /// Returns a candidate as E0244 names it: the call's name with the simple names of the candidate's Java
    /// parameter types, such as `'pick(Named)'`, or `'new Overloads(int, String)'` for a constructor.
    private static String describe(String name, JavaMethod candidate) {
        var parameters = new StringJoiner(", ", "(", ")");
        for (var parameter : candidate.parameters()) {
            parameters.add(parameter.javaClass().getSimpleName());
        }
        return "'" + name + parameters + "'";
    }

    private static List<Type> parameterTypes(JavaMethod method) {
        return method.parameters().stream().map(JavaTypes::parameterType).toList();
    }

    /// The method or constructor a call selects, and its arguments, each of a type its parameter accepts.
    record Selected(JavaMethod method, List<BoundExpression> arguments) {

        Selected {
            arguments = List.copyOf(arguments);
        }
    }
}
