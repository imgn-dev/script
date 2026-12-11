package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodType;
import java.util.List;

/// An event the engine declares (milestone 6 design 9.1): its path, in the namespace of events, and the
/// parameters its handlers receive. A raise is a call of a function of this signature that returns nothing:
/// scripts raise it through the call site of their VM, as they call a host function, and the host through a
/// functional interface whose method takes exactly the Java types of [#methodType()].
///
/// @param path the event's path, such as `entityHit` or `player.enteredArea`, written after `events.`
/// @param raiseSignature the parameter types of a raise, the unit result, and the Java types of a raise: `int`,
///     `float`, `boolean`, `String`, a declared class, or the record class the host named for a struct
public record EventSignature(String path, FunctionSignature raiseSignature) {

    /// Returns the script types of the event's parameters, in order.
    public List<Type> parameterTypes() {
        return raiseSignature.parameterTypes();
    }

    /// Returns the Java type of a raise, `(P...)V`, which names the record class of each struct parameter.
    public MethodType methodType() {
        return raiseSignature.methodType();
    }

    /// Returns how messages show the event's parameters: `1 parameter`, `2 parameters`.
    public String parameterCountText() {
        var count = parameterTypes().size();
        return count == 1 ? "1 parameter" : count + " parameters";
    }
}
