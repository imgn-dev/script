package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.ClassModel;
import be.imgn.script.internal.java.JavaMethod;
import java.util.Objects;

/// What the binders need to know of a call of a Java method or constructor that maps exceptions to results
/// (milestone 3 design 6.2): its member, and how diagnostics name it and the exceptions it maps.
final class MappedCalls {

    /// The name of the constructors, in linkage constant names as in `ClassDeclaration.mapException`.
    private static final String CONSTRUCTOR_NAME = "new";

    private MappedCalls() {}

    /// Returns whether `expression` is a call of a Java method or constructor that maps exceptions to results: a
    /// [ResultType] value that comes from Java, not from the script (milestone 4 design 3.2).
    static boolean isMappedCall(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.JavaCall call -> call.type() instanceof ResultType;
            case BoundExpression.JavaNew construction -> construction.type() instanceof ResultType;
            default -> false;
        };
    }

    /// Returns the member `expression`, a mapped call ([#isMappedCall(BoundExpression)]), calls.
    ///
    /// @throws IllegalArgumentException if it is not a mapped call
    static JavaMethod memberOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.JavaCall call when call.type() instanceof ResultType -> call.method();
            case BoundExpression.JavaNew construction
            when construction.type() instanceof ResultType -> construction.constructor();
            default -> throw new IllegalArgumentException("not a mapped call: " + expression);
        };
    }

    /// Returns how diagnostics name `member`: its name, or `new C` for a constructor of the class `C`.
    static String displayName(JavaMethod member) {
        return member.kind() == JavaMethod.Kind.CONSTRUCTOR
                ? CONSTRUCTOR_NAME + " " + member.declaringClass().scriptName()
                : member.name();
    }

    /// Returns the simple names of the exception types `member` maps, in mapping order, separated by `, ` and by
    /// ` or ` before the last: `A, B or C`.
    static String exceptionNames(JavaMethod member) {
        var mapping = Objects.requireNonNull(member.exceptionMapping(), "not mapped");
        var names = mapping.exceptionTypes().stream().map(Class::getSimpleName).toList();
        var last = names.getLast();
        if (names.size() == 1) {
            return last;
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + last;
    }

    /// Returns the linkage constant of the exception mapping of `member`, a mapped call's member seen through
    /// `model`'s class (plan amendment 10).
    static MappingConstant constantOf(JavaMethod member, ClassModel model) {
        var isConstructor = member.kind() == JavaMethod.Kind.CONSTRUCTOR;
        var overloads = isConstructor ? model.constructors() : model.methods(member.name());
        var memberName = isConstructor ? CONSTRUCTOR_NAME : member.name();
        var name = model.declaredClass().scriptName() + "$" + memberName;
        var mappingsDiffer =
                overloads.stream().map(JavaMethod::exceptionMapping).distinct().count() > 1;
        if (mappingsDiffer) {
            name += "$" + overloads.indexOf(member);
        }
        return new MappingConstant(model.declaredClass(), member, name);
    }
}
