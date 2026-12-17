package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import org.jspecify.annotations.Nullable;

/// The host's handle on a global variable of a [Vm], returned by [Vm#defineVariable(String, ScriptType, Object)],
/// [Vm#defineReadOnlyVariable(String, ScriptType, Object)] and [Vm#variable(String)].
///
/// A handle reads and writes the variable's storage directly, so a host that updates a value every frame pays no name
/// lookup, and the typed accessors ([#getInt()], [#setLong(long)]...) no boxing:
///
/// ```java
/// var level = vm.defineReadOnlyVariable("character.current.level", ScriptType.I32, 1);
/// level.setInt(level.getInt() + 1);
/// ```
///
/// The host can set a variable that is read-only to scripts. Like its VM, a handle is confined to one thread at a
/// time.
///
/// [Vm#variable(String)] also returns a variable a module published with `export global var` (`waveNumber`), when
/// its type is one a host variable can have: the host reads it, and only the module's code changes it, so every
/// setter throws [IllegalStateException].
///
/// A variable of a struct type, defined with the token of a record declared or mapped as a struct
/// (`ScriptType.of(Position.class)`), is read and written as instances of that record: [#get()] builds a new record
/// from the variable's fields each time, [#set(Object)] reads every component of the record before it changes any
/// field, and the typed accessors throw [IllegalStateException]. The variable stores the fields, not the record, so
/// changing what a record's accessors return after [#set(Object)] does not change the variable.
///
/// A handle stays valid while its definition does: redefining the variable with the same type (for a struct, the
/// same record class) and read-only flag keeps it, but a redefinition that changes either, or makes the path a
/// constant or a function, retires the definition. Every read or write through a handle of a retired definition
/// throws [IllegalStateException], so that the host never writes to a variable no code reads any more; [#name()],
/// [#type()] and [#isReadOnly()] still describe the retired definition.
///
/// @since 0.1.0
public final class GlobalVariable {

    private final GlobalEntry entry;
    private final VmRuntime runtime;

    /// The variable's script type.
    private final Type scriptType;

    /// The record class of a struct variable, or `null`.
    private final @Nullable Class<? extends Record> record;

    private final boolean readOnly;
    private final ScriptType type;

    /// The module that published the variable, which only its code changes, or `null` for a host variable.
    private final @Nullable String owner;

    /// Returns a handle on the variable of `entry`: a host variable, or a module's published variable of a type a
    /// host variable can have (milestone 6 design 7.2).
    ///
    /// @throws IllegalArgumentException if `entry` is a published variable of another type
    GlobalVariable(GlobalEntry entry, VmRuntime runtime) {
        this.entry = entry;
        this.runtime = runtime;
        var definition = entry.record();
        if (definition.signature() instanceof PublishedSignature(ModuleExport.VariableExport variable)) {
            var publisher = requireNonNull(definition.module(), "module");
            this.scriptType = variable.type();
            this.record = null;
            this.readOnly = true;
            this.type = publishedType(definition.path(), publisher, variable.type());
            this.owner = publisher;
        } else {
            var variable = (VariableSignature) definition.signature();
            var recordClass = variable.record();
            this.scriptType = variable.type();
            this.record = recordClass;
            this.readOnly = variable.readOnly();
            this.type = recordClass == null ? HostTypes.toScriptType(scriptType) : ScriptType.of(recordClass);
            this.owner = null;
        }
    }

    /// Returns the token of `variableType`, the type of the variable `path` the module `publisher` published.
    ///
    /// @throws IllegalArgumentException if a host variable cannot have that type
    private static ScriptType publishedType(String path, String publisher, Type variableType) {
        if (!HostTypes.isHostVariableType(variableType)) {
            throw new IllegalArgumentException("'" + path + "' is a variable of module '" + publisher + "' of type '"
                    + variableType.displayName() + "', which the host cannot read: only a variable of type i32, i64, "
                    + "f32, bool, string or a declared class, nullable or not, can be read; see its value with "
                    + "Vm.console() or Vm.inspect()");
        }
        return HostTypes.toScriptType(variableType);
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

    /// Returns whether scripts may only read the variable; the host can always set a variable it defined. A
    /// variable a module published is read-only to every other script, and to the host.
    ///
    /// @return whether the variable is read-only to scripts
    /// @since 0.1.0
    public boolean isReadOnly() {
        return readOnly;
    }

    /// Returns the value of an `i32` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `i32`, or its definition was retired
    /// @since 0.1.0
    public int getInt() {
        runtime.requireUsable();
        return ((I32Cell) cellOfType(ScriptType.I32)).get();
    }

    /// Sets the value of an `i32` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `i32`, a module published it, or its
    ///     definition was retired
    /// @since 0.1.0
    public void setInt(int value) {
        runtime.requireUsable();
        ((I32Cell) writableCellOfType(ScriptType.I32)).set(value);
        runtime.afterHostWrite();
    }

    /// Returns the value of an `i64` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `i64`, or its definition was retired
    /// @since 0.1.0
    public long getLong() {
        runtime.requireUsable();
        return ((I64Cell) cellOfType(ScriptType.I64)).get();
    }

    /// Sets the value of an `i64` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `i64`, a module published it, or its
    ///     definition was retired
    /// @since 0.1.0
    public void setLong(long value) {
        runtime.requireUsable();
        ((I64Cell) writableCellOfType(ScriptType.I64)).set(value);
        runtime.afterHostWrite();
    }

    /// Returns the value of an `f32` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `f32`, or its definition was retired
    /// @since 0.1.0
    public float getFloat() {
        runtime.requireUsable();
        return ((F32Cell) cellOfType(ScriptType.F32)).get();
    }

    /// Sets the value of an `f32` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `f32`, a module published it, or its
    ///     definition was retired
    /// @since 0.1.0
    public void setFloat(float value) {
        runtime.requireUsable();
        ((F32Cell) writableCellOfType(ScriptType.F32)).set(value);
        runtime.afterHostWrite();
    }

    /// Returns the value of a `bool` variable.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable is not of type `bool`, or its definition was retired
    /// @since 0.1.0
    public boolean getBoolean() {
        runtime.requireUsable();
        return ((BoolCell) cellOfType(ScriptType.BOOL)).get();
    }

    /// Sets the value of a `bool` variable.
    ///
    /// @param value the new value
    /// @throws IllegalStateException if the variable is not of type `bool`, a module published it, or its
    ///     definition was retired
    /// @since 0.1.0
    public void setBoolean(boolean value) {
        runtime.requireUsable();
        ((BoolCell) writableCellOfType(ScriptType.BOOL)).set(value);
        runtime.afterHostWrite();
    }

    /// Returns the value of the variable, boxed: an `Integer`, `Long`, `Float`, `Boolean` or `String`, or for the
    /// type of a Java class the object itself; `null` only for a nullable type, such as `string?`. For a struct
    /// type, a new instance of the variable's record, built from its fields, nested records included.
    ///
    /// @return the current value
    /// @throws IllegalStateException if the variable's definition was retired, before the call or, for a struct, by
    ///     the code of the record while it is read
    /// @throws RuntimeException any exception the record's constructor throws, unchanged
    /// @since 0.1.0
    public @Nullable Object get() {
        runtime.requireUsable();
        requireLive();
        var bridge = entry.structBridge();
        return bridge == null ? Cells.get(entry.cell()) : bridge.getter().get();
    }

    /// Sets the value of the variable from a boxed value of its type's exact class: an `Integer` for `i32`, a
    /// `Long` for `i64`, a `Float` for `f32`, a `Boolean` for `bool`, a `String` for `string`; for the type of a
    /// Java class, an instance of the class. Only a nullable type, such as `string?`, admits `null`. For a struct
    /// type, an instance of exactly the variable's record class (not another record mapped to the same struct),
    /// whose components are all read before any field of the variable changes: if an accessor throws, the variable
    /// keeps its value.
    ///
    /// @param value the new value
    /// @throws NullPointerException if `value` is `null` and the variable's type is not nullable
    /// @throws IllegalArgumentException if `value` is not of the variable's type
    /// @throws IllegalStateException if the variable's definition was retired, before the call or, for a struct, by
    ///     the code of the record while it is read, or a module published the variable
    /// @throws ScriptTrap of kind [TrapKind#JAVA_RETURNED_NULL] if a component of the record that its struct
    ///     declares non-null is `null`, with no script frame and no module at fault; the variable keeps its value
    /// @throws RuntimeException any exception an accessor of the record throws, unchanged
    /// @since 0.1.0
    public void set(@Nullable Object value) {
        runtime.requireUsable();
        requireLive();
        requireWritable();
        HostTypes.requireValue(scriptType, record, value, "value", "the value of '" + name() + "'");
        var before = runtime.hostVariableBytes(entry);
        var bridge = entry.structBridge();
        if (bridge == null) {
            Cells.set(entry.cell(), value);
        } else {
            bridge.setter().set(requireNonNull(value));
        }
        // The host's write changes the VM's size without a check, as a definition does (milestone 8 design VS2).
        runtime.adjustSize(runtime.hostVariableBytes(entry) - before);
        if (bridge != null) {
            // The record's accessors may have retired the definition, whose cells no code reads any more.
            requireLive();
        }
        runtime.afterHostWrite();
    }

    /// Returns a description of the variable, for debugging.
    ///
    /// @return a description of this variable
    /// @since 0.1.0
    @Override
    public String toString() {
        return "GlobalVariable[" + name() + ": " + entry.record().signature().describe()
                + (entry.retired() ? ", retired]" : "]");
    }

    private Object cellOfType(ScriptType expected) {
        requireLive();
        if (!type.equals(expected)) {
            throw new IllegalStateException(
                    "'" + name() + "' is of type '" + type.name() + "', not '" + expected.name() + "'");
        }
        return entry.cell();
    }

    private Object writableCellOfType(ScriptType expected) {
        var cell = cellOfType(expected);
        requireWritable();
        return cell;
    }

    private void requireWritable() {
        if (owner != null) {
            throw new IllegalStateException("cannot set '" + name() + "': it belongs to module '" + owner
                    + "', and only its module changes it");
        }
    }

    private void requireLive() {
        var retiredBy = entry.retiredBy();
        if (retiredBy != null) {
            throw new IllegalStateException(
                    "the definition of global variable '" + name() + "' was retired by " + retiredBy);
        }
    }
}
