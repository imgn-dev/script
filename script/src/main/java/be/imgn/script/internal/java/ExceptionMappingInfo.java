package be.imgn.script.internal.java;

import java.util.List;

/// The exceptions mapped to results for a method or constructor (milestone 3 design 6.2): a call of it has the
/// type `Result<T, E>`, where `E` is [#errorType()].
///
/// @param exceptionTypes the mapped exception types, in the order the declarations named them; a thrown exception
///     that is an instance of one of them becomes an `Err`
/// @param errorType the type of an `Err`'s value: the first declared class on the superclass chain of the first
///     mapped type that is a supertype of every mapped type, else the non-null `string` (the exception's message)
public record ExceptionMappingInfo(List<Class<? extends Exception>> exceptionTypes, JavaValueType errorType) {

    public ExceptionMappingInfo {
        exceptionTypes = List.copyOf(exceptionTypes);
    }
}
