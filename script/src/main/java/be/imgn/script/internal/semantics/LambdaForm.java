package be.imgn.script.internal.semantics;

/// How a lambda that captures is compiled (milestone 6 design 2.2, F11 rule 1). The form never changes the
/// lambda's identity (design 1.6).
public enum LambdaForm {

    /// A function value on the heap, created where the lambda stands (design F4).
    ALLOCATING,

    /// No value: a method of the module class that takes the captures as leading parameters, called with
    /// `invokestatic` where the lambda is called where it is written, or through the `let` local it is bound
    /// to, whose every mention is a callee.
    DIRECT,

    /// A value from the VM's arena, borrowed for the script call the lambda is written directly as an argument of
    /// (design F11).
    SCOPED,

    /// No value: the body is compiled into the loop of the collection member the lambda is written directly as
    /// an argument of (design 4.2), its parameter bound to each element in turn.
    INLINED
}
