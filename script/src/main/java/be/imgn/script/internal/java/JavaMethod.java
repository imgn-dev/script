package be.imgn.script.internal.java;

import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Executable;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A visible constructor or method of a declared class (milestone 3 design 2.1).
///
/// @param declaringClass the declared class that declares it
/// @param name its Java name: `<init>` for a constructor
/// @param kind constructor, static method or instance method
/// @param parameters the types of its parameters, erased, with their nullness
/// @param result the type of its result, erased, with its nullness: [JavaValueType.Primitive] of `void` for a
///     method without a result, and the non-null declared class for a constructor
/// @param exceptionMapping the exceptions mapped to results for this method (design 6.2), or `null` if none is
/// @param member the declaration it stands for: the constructor, or, of the method and the declarations it
///     overrides, the one whose types it has
public record JavaMethod(
        DeclaredClass declaringClass,
        String name,
        Kind kind,
        List<JavaValueType> parameters,
        JavaValueType result,
        @Nullable ExceptionMappingInfo exceptionMapping,
        Executable member)
        implements JavaMember {

    public JavaMethod {
        parameters = List.copyOf(parameters);
    }

    @Override
    public boolean isStatic() {
        return kind == Kind.STATIC_METHOD;
    }

    /// Returns the erased descriptor, which a reference to the method names.
    public MethodTypeDesc descriptor() {
        var resultDescriptor = kind == Kind.CONSTRUCTOR ? ConstantDescs.CD_void : result.descriptor();
        var parameterDescriptors =
                parameters.stream().map(JavaValueType::descriptor).toList();
        return MethodTypeDesc.of(resultDescriptor, parameterDescriptors);
    }

    /// What kind of executable member a [JavaMethod] is.
    public enum Kind {
        CONSTRUCTOR,
        STATIC_METHOD,
        INSTANCE_METHOD
    }
}
