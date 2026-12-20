package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.jspecify.annotations.Nullable;

/// Adapts the implementation of a host function to the script semantics of a call (design 9): an exception it throws
/// becomes a [TrapKind#JAVA_EXCEPTION] trap, and a `null` it returns for a reference type (a `string`, a declared
/// class, milestone 3 design 1.3, or a record declared or mapped as a struct, milestone 4 design 8.2) a
/// [TrapKind#JAVA_RETURNED_NULL] trap, so that no Java exception and no `null` reaches script code; generated code
/// then checks the non-null components of a record it reads. A [ScriptTrap] it throws, raised by script code it
/// called back into, passes through, given the frames of the script code that called the function if it lacks them
/// (design 5.6); JVM errors are not caught.
///
/// The adaptation is built from method handle combinators, so that no Java code catches the exception: the handler
/// runs while the script frames that called the function are still on the stack, and each trap takes its own stack
/// trace, whose innermost script frame is the calling line. Generated code never names this class: it reaches the
/// adapted handle through the function's call site.
final class HostCallAdapter {

    private static final MethodHandle TO_TRAP;
    private static final MethodHandle REQUIRE_NON_NULL_RESULT;

    static {
        try {
            var lookup = MethodHandles.lookup();
            TO_TRAP = lookup.findStatic(
                    HostCallAdapter.class, "toTrap", MethodType.methodType(ScriptTrap.class, Exception.class));
            REQUIRE_NON_NULL_RESULT = lookup.findStatic(
                    HostCallAdapter.class, "requireNonNullResult", MethodType.methodType(void.class, Object.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostCallAdapter() {}

    // [#toTrap(Exception)] and [#requireNonNullResult(Object)] are package-private, not private, because only their
    // method handles use them.

    /// Returns `implementation` adapted to the script semantics: of the same type, it throws a trap where
    /// `implementation` throws an exception or returns `null`.
    static MethodHandle adapt(MethodHandle implementation) {
        var type = implementation.type();
        // The handler receives the exception followed by the call's arguments, which it ignores, and throws the trap.
        var throwTrap = MethodHandles.filterReturnValue(
                TO_TRAP, MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var handler = MethodHandles.dropArguments(throwTrap, 1, type.parameterList());
        var trapping = MethodHandles.catchException(implementation, Exception.class, handler);
        var returnType = type.returnType();
        if (returnType.isPrimitive()) {
            return trapping;
        }
        // The check takes the result as an Object, which needs no cast, and the identity hands it on: so a function
        // of a declared class's or a record's type uses the same adapters as one of its erased type, which
        // pre-linking ran.
        var checkResult = REQUIRE_NON_NULL_RESULT.asType(MethodType.methodType(void.class, returnType));
        var checkedResult = MethodHandles.foldArguments(MethodHandles.identity(returnType), checkResult);
        return MethodHandles.filterReturnValue(trapping, checkedResult);
    }

    /// Returns the trap for an exception a host function threw: the exception itself if it is a trap, a nested
    /// call's, given the script frames of the call (design 5.6), otherwise a new [TrapKind#JAVA_EXCEPTION] trap
    /// caused by it, with the stack trace of the script call.
    static ScriptTrap toTrap(Exception exception) {
        if (exception instanceof ScriptTrap trap) {
            ApiAccess.factory().addOuterFrames(trap);
            return trap;
        }
        return ApiAccess.factory().newScriptTrapAtCaller(TrapKind.JAVA_EXCEPTION, exception);
    }

    /// Checks the result of a host function declared to return a reference.
    ///
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if it is `null`
    static void requireNonNullResult(@Nullable Object result) {
        if (result == null) {
            throw ApiAccess.factory().newScriptTrap(TrapKind.JAVA_RETURNED_NULL);
        }
    }
}
