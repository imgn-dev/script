package be.imgn.script;

import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import org.jspecify.annotations.Nullable;

/// The host's handle on a global variable of a [Vm], returned by [Vm#defineVariable(String, ScriptType, Object)],
/// [Vm#defineReadOnlyVariable(String, ScriptType, Object)] and [Vm#variable(String)].
///
/// A handle reads and writes the variable's storage directly, so a host that updates a value every frame pays no name
/// lookup, and the typed accessors ([#getInt()], [#setFloat(float)]...) no boxing:
///
/// ```java
/// var level = vm.defineReadOnlyVariable("character.current.level", ScriptType.I32, 1);
/// level.setInt(level.getInt() + 1);
/// ```
///
/// The host can set a variable that is read-only to scripts. Like its VM, a handle is confined to one thread at a
/// time.
///
/// A handle stays valid while its definition does: redefining the variable with the same type and read-only flag keeps
/// it, but a redefinition that changes either, or makes the path a constant or a function, retires the definition.
/// Every read or write through a handle of a retired definition throws [IllegalStateException], so that the host
/// never writes to a variable no code reads any more; [#name()], [#type()] and [#isReadOnly()] still describe the
/// retired definition.
///
/// @since 0.1.0
public final class GlobalVariable {

    private final GlobalEntry entry;
    private final VariableSignature signature;
    private final ScriptType type;

    GlobalVariable(GlobalEntry entry) {
        this.entry = entry;
        this.signature = (VariableSignature) entry.record().signature();
        this.type = HostTypes.toScriptType(signature.type());
    }

    /// Returns the variable's path, such as `gold` or `character.current.level`.
    ///
    /// @return the path of the variable
    /// @since 0.1.0
    public String name() {
        return entry.record().path();
    }

    /// Returns the variable's type.
    ///
    /// @return the type of the variable
    /// @since 0.1.0
    public ScriptType type() {
        return type;
    }

    /// Returns whether scripts may only read the variable; the host can always set it.
    ///
    /// @return whether the variable is read-only to scripts
    /// @since 0.1.0
    public boolean isReadOnly() {
        return signature.readOnly();
    }

    /// Returns the value of an `i32` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `i32`, or its definition was retired
    /// @since 0.1.0
    public int getInt() {
        return ((I32Cell) cellOfType(ScriptType.I32)).get();
    }

    /// Sets the value of an `i32` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `i32`, or its definition was retired
    /// @since 0.1.0
    public void setInt(int value) {
        ((I32Cell) cellOfType(ScriptType.I32)).set(value);
    }

    /// Returns the value of an `f32` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `f32`, or its definition was retired
    /// @since 0.1.0
    public float getFloat() {
        return ((F32Cell) cellOfType(ScriptType.F32)).get();
    }

    /// Sets the value of an `f32` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `f32`, or its definition was retired
    /// @since 0.1.0
    public void setFloat(float value) {
        ((F32Cell) cellOfType(ScriptType.F32)).set(value);
    }

    /// Returns the value of a `bool` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `bool`, or its definition was retired
    /// @since 0.1.0
    public boolean getBoolean() {
        return ((BoolCell) cellOfType(ScriptType.BOOL)).get();
    }

    /// Sets the value of a `bool` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `bool`, or its definition was retired
    /// @since 0.1.0
    public void setBoolean(boolean value) {
        ((BoolCell) cellOfType(ScriptType.BOOL)).set(value);
    }

    /// Returns the value of the variable, boxed: an `Integer`, `Float`, `Boolean` or `String`, or for the type of a
    /// Java class the object itself; `null` only for a nullable type, such as `string?`.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable's definition was retired
    /// @since 0.1.0
    public @Nullable Object get() {
        return Cells.get(liveCell());
    }

    /// Sets the value of the variable from a boxed value of its type's exact class: an `Integer` for `i32`, a `Float`
    /// for `f32`, a `Boolean` for `bool`, a `String` for `string`; for the type of a Java class, an instance of the
    /// class. Only a nullable type, such as `string?`, admits `null`.
    ///
    /// @param value the new value
    /// @throws NullPointerException if `value` is `null` and the variable's type is not nullable
    /// @throws IllegalArgumentException if `value` is not of the variable's type
    /// @throws IllegalStateException if the variable's definition was retired
    /// @since 0.1.0
    public void set(@Nullable Object value) {
        var cell = liveCell();
        HostTypes.requireValue(signature.type(), value, "value", "the value of '" + name() + "'");
        Cells.set(cell, value);
    }

    /// Returns a description of the variable, for debugging.
    ///
    /// @return a description of this variable
    /// @since 0.1.0
    @Override
    public String toString() {
        return "GlobalVariable[" + name() + ": " + signature.describe() + (entry.retired() ? ", retired]" : "]");
    }

    private Object cellOfType(ScriptType expected) {
        var cell = liveCell();
        if (!type.equals(expected)) {
            throw new IllegalStateException(
                    "'" + name() + "' is of type '" + type.name() + "', not '" + expected.name() + "'");
        }
        return cell;
    }

    private Object liveCell() {
        if (entry.retired()) {
            throw new IllegalStateException(
                    "the definition of global variable '" + name() + "' was retired by an incompatible redefinition");
        }
        return entry.cell();
    }
}
