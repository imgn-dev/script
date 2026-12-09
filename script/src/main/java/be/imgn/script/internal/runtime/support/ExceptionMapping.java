package be.imgn.script.internal.runtime.support;

import java.util.List;

/// The exception types a Java method or constructor maps to results (milestone 3 design 6.2), which the handler of
/// a mapped call tests the exception it caught against (design 7.5): a mapped exception becomes an `Err`, any other
/// one still traps. The generated code never names the mapped classes, which need not be declared: it loads this
/// object through a linkage constant.
///
/// Immutable: the engine creates one per distinct mapping when it is built, and its VMs share it.
public final class ExceptionMapping {

    private final Class<?>[] exceptionTypes;

    /// Creates the mapping of `exceptionTypes`.
    public ExceptionMapping(List<Class<? extends Exception>> exceptionTypes) {
        this.exceptionTypes = exceptionTypes.toArray(new Class<?>[0]);
    }

    /// Returns whether `exception` is an instance of one of the mapped types.
    public boolean matches(Exception exception) {
        for (var exceptionType : exceptionTypes) {
            if (exceptionType.isInstance(exception)) {
                return true;
            }
        }
        return false;
    }
}
