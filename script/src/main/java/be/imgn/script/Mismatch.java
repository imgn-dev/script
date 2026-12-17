package be.imgn.script;

import static be.imgn.script.MismatchTexts.shown;
import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

/// A difference between a save and the code that restores it: something the save holds that the current code has
/// no place for, or a place the current code has that the save cannot fill.
///
/// Matching a save to the current code asks a [Migration] once for each mismatch, in a fixed order, and the
/// [Resolution] it answers decides what becomes of the saved state. Each record says which resolutions it
/// accepts; [Resolution#fail()] is always accepted, and any other answer counts as `fail`. Restoring throws a
/// [StateMismatchException] listing every mismatch that resolved to `fail`.
///
/// Names in mismatches are as the language writes them: a module's type by its module and name
/// (`combat.Damage`), a variant's field by its type and variant (`combat.Shape.Circle`), a positional field by
/// its position (`0`). A **path** names where a value is held: a module variable by its module and name
/// (`combat.target`), a saved host variable by `global` and its path, then the fields, elements (`[3]`), map
/// values (`["key"]`), captures and variants (`Some.0`) inside it.
///
/// The interface is sealed so that a host can switch over every kind of mismatch; a later version may add a
/// record, which such a switch then has to handle.
///
/// @since 0.1.0
public sealed interface Mismatch {

    /// Returns the description of the mismatch, as a failure reports it. Each name, type, path and reason in it is
    /// cut at 200 characters, ending with `…`, so that a description stays short whatever the save names; the
    /// record's components keep them whole.
    ///
    /// @return the description
    /// @since 0.1.0
    String description();

    /// The save holds a module the current code does not have. Accepts `drop` (its state is not restored) and
    /// `rename` (its state goes to the current module of that name). A module is known by its name alone, so a
    /// script moved to another folder is this mismatch for its old name (`monsters.skeleton`), answered by
    /// `rename("undead.skeleton")`.
    ///
    /// @param module the saved module's name, dotted for a module of a folder (`monsters.skeleton`); a save from an
    ///     untrusted source may hold any string
    /// @since 0.1.0
    record ModuleMissing(String module) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public ModuleMissing {
            requireNonNull(module, "module");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "module '" + shown(module) + "' is not in the current code";
        }
    }

    /// A saved module variable is not in the current code. Accepts `drop` (its value is not restored) and
    /// `rename` (its value goes to the current variable of that name, whose initialiser then does not run).
    ///
    /// @param module the module's name
    /// @param variable the variable's name
    /// @param type the variable's saved type
    /// @since 0.1.0
    record VariableMissing(String module, String variable, String type) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public VariableMissing {
            requireNonNull(module, "module");
            requireNonNull(variable, "variable");
            requireNonNull(type, "type");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "module '" + shown(module) + "': variable '" + shown(variable) + "' of type '" + shown(type)
                    + "' is not in the current code";
        }
    }

    /// A module variable's type changed. Accepts `reset` (its initialiser runs) and `convert` (a converter maps
    /// the saved value, when both types are scalar types).
    ///
    /// @param module the module's name
    /// @param variable the variable's name
    /// @param savedType the variable's saved type
    /// @param currentType its current type
    /// @since 0.1.0
    record VariableTypeChanged(String module, String variable, String savedType, String currentType)
            implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public VariableTypeChanged {
            requireNonNull(module, "module");
            requireNonNull(variable, "variable");
            requireNonNull(savedType, "savedType");
            requireNonNull(currentType, "currentType");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "module '" + shown(module) + "': variable '" + shown(variable) + "' was of type '" + shown(savedType)
                    + "' and is now of type '" + shown(currentType) + "'";
        }
    }

    /// A saved host variable has no writable counterpart of a script-value type: the host does not define it
    /// (`is not defined`), or defines it read-only (`is now read-only`), as a constant (`is now a constant`) or
    /// with a Java type (`is now of a Java type`). Accepts `drop` and `rename`.
    ///
    /// @param path the host variable's path
    /// @param type its saved type
    /// @param reason why it does not match
    /// @since 0.1.0
    record HostVariableMissing(String path, String type, String reason) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public HostVariableMissing {
            requireNonNull(path, "path");
            requireNonNull(type, "type");
            requireNonNull(reason, "reason");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "host variable '" + shown(path) + "' of type '" + shown(type) + "' " + shown(reason);
        }
    }

    /// A host variable's type changed. Accepts `reset` (the host's value stays) and, for a saved value of a
    /// scalar type, `convert`.
    ///
    /// @param path the host variable's path
    /// @param savedType its saved type
    /// @param currentType its current type
    /// @since 0.1.0
    record HostVariableTypeChanged(String path, String savedType, String currentType) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public HostVariableTypeChanged {
            requireNonNull(path, "path");
            requireNonNull(savedType, "savedType");
            requireNonNull(currentType, "currentType");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "host variable '" + shown(path) + "' was of type '" + shown(savedType) + "' and is now of type '"
                    + shown(currentType) + "'";
        }
    }

    /// A struct, sum type or Java class the saved data uses is not in the current code. Accepts `rename`, which
    /// gives the current type's name as the language writes it outside every module (`combat.Hit`), and `drop`:
    /// the type is gone, and each holder whose saved type mentions it, a variable, a host variable or a field,
    /// is then asked about its own type change, which accepts `reset` but not `convert`, since no value of a gone
    /// type is kept. A `TypeMissing` that fails is enough to fail the restore: the holders of its type are not
    /// asked about.
    ///
    /// @param type the saved type's name
    /// @since 0.1.0
    record TypeMissing(String type) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public TypeMissing {
            requireNonNull(type, "type");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "type '" + shown(type) + "' is not in the current code";
        }
    }

    /// A saved field of a struct or a variant is not in the current type. Accepts `drop` and `rename`.
    ///
    /// @param type the type, or the type and variant for a variant's field
    /// @param field the field's name
    /// @since 0.1.0
    record FieldMissing(String type, String field) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public FieldMissing {
            requireNonNull(type, "type");
            requireNonNull(field, "field");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "'" + shown(type) + "' has no field '" + shown(field) + "' in the current code";
        }
    }

    /// A struct has a new field without a default, whose type has no zero value. Accepts `replace` with a
    /// scalar host value, for a field of a scalar type.
    ///
    /// @param type the type, or the type and variant for a variant's field
    /// @param field the new field's name
    /// @param fieldType its type
    /// @since 0.1.0
    record FieldAdded(String type, String field, String fieldType) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public FieldAdded {
            requireNonNull(type, "type");
            requireNonNull(field, "field");
            requireNonNull(fieldType, "fieldType");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "'" + shown(type) + "' has a new field '" + shown(field) + "' of type '" + shown(fieldType)
                    + "' without a default";
        }
    }

    /// A field's type changed, or the type of a lambda's capture (the type is then the lambda). Accepts `reset`
    /// (its default, or its type's zero value) and `convert` (a converter maps the saved value, when both types
    /// are scalar types).
    ///
    /// @param type the type, or the type and variant for a variant's field
    /// @param field the field's name
    /// @param savedType its saved type
    /// @param currentType its current type
    /// @since 0.1.0
    record FieldTypeChanged(String type, String field, String savedType, String currentType) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public FieldTypeChanged {
            requireNonNull(type, "type");
            requireNonNull(field, "field");
            requireNonNull(savedType, "savedType");
            requireNonNull(currentType, "currentType");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "field '" + shown(type) + "." + shown(field) + "' was of type '" + shown(savedType)
                    + "' and is now of type '" + shown(currentType) + "'";
        }
    }

    /// A variant that saved values select is not in the current sum type. Accepts `rename`.
    ///
    /// @param type the sum type
    /// @param variant the variant's name
    /// @since 0.1.0
    record VariantMissing(String type, String variant) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public VariantMissing {
            requireNonNull(type, "type");
            requireNonNull(variant, "variant");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "'" + shown(type) + "' has no variant '" + shown(variant) + "' in the current code";
        }
    }

    /// A saved function value cannot be bound to the current code: its function `is not in the current code`,
    /// `has another type`, or its lambda's `captures differ`. Accepts `rename`, `rebind`, `unavailable` and
    /// `cancel`.
    ///
    /// The report of a reload also lists, with the path `<held by Java>`, each slot of a named function or
    /// lambda the reload retired, whose values Java may hold and which then trap with `function unavailable`:
    /// its function `was retired by a reload: its layout changed`, or `was retired by a reload: it is not in
    /// the current code` (a lambda whose body changed included). No migration is asked about these.
    ///
    /// @param function the function, as a stack frame names it
    /// @param functionType its type
    /// @param reason why it cannot be bound
    /// @param path where a value of it is held: the first place met
    /// @since 0.1.0
    record FunctionMissing(String function, String functionType, String reason, String path) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public FunctionMissing {
            requireNonNull(function, "function");
            requireNonNull(functionType, "functionType");
            requireNonNull(reason, "reason");
            requireNonNull(path, "path");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "function '" + shown(function) + "' of type '" + shown(functionType) + "' " + shown(reason)
                    + ", held at '" + shown(path) + "'";
        }
    }

    /// A saved lambda or declared handler is bound to an edited one of the current code: one whose code differs.
    /// Accepts `accept` and `unavailable`. Both are named by module and enclosing functions, as a stack frame names
    /// them, with the ordinal of each lambda and handler among its siblings: `combat.make.<lambda>#2`.
    ///
    /// @param saved the saved lambda or handler
    /// @param current the current one
    /// @param unique whether it was the only candidate, which no other saved one claimed
    /// @since 0.1.0
    record LambdaSubstituted(String saved, String current, boolean unique) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public LambdaSubstituted {
            requireNonNull(saved, "saved");
            requireNonNull(current, "current");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            var text = "lambda '" + shown(saved) + "' is bound to the edited lambda '" + shown(current) + "'";
            return unique ? text : text + " (ambiguous)";
        }
    }

    /// An event that saved subscriptions are active on `is not declared` by the restoring engine, or `has other
    /// parameter types`. Accepts `cancel` (its subscriptions load cancelled) and `rename`.
    ///
    /// @param path the event's path
    /// @param reason why it does not match
    /// @since 0.1.0
    record EventMissing(String path, String reason) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public EventMissing {
            requireNonNull(path, "path");
            requireNonNull(reason, "reason");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "event '" + shown(path) + "' " + shown(reason);
        }
    }

    /// The restoring engine has no codec of the name a saved Java value was written with. Accepts `replace`,
    /// whose value then stands for every value of that codec.
    ///
    /// @param codec the codec's name
    /// @param path where a value of it is held: the first place met
    /// @since 0.1.0
    record CodecMissing(String codec, String path) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public CodecMissing {
            requireNonNull(codec, "codec");
            requireNonNull(path, "path");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "no codec named '" + shown(codec) + "' for the value at '" + shown(path) + "'";
        }
    }

    /// A saved constant of a declared enum class is not a constant of the restoring engine's class. Accepts
    /// `replace`, whose value then stands for every value of that constant.
    ///
    /// @param enumClass the enum class's script name
    /// @param constant the constant's name
    /// @param path where it is held: the first place met
    /// @since 0.1.0
    record EnumConstantMissing(String enumClass, String constant, String path) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public EnumConstantMissing {
            requireNonNull(enumClass, "enumClass");
            requireNonNull(constant, "constant");
            requireNonNull(path, "path");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "enum '" + shown(enumClass) + "' has no constant '" + shown(constant) + "' (value at '" + shown(path)
                    + "')";
        }
    }

    /// A saved value cannot become a value of the current code: a codec or a converter failed or returned what
    /// the place cannot hold, a Java value is not an instance of the place's class, or a conversion made two
    /// keys of a map equal. Accepts `replace` with a scalar host value, and, for a map's keys, `drop` (the later
    /// entry of each pair of equal keys is dropped).
    ///
    /// @param path where the value is held
    /// @param reason why it was rejected
    /// @param value the rejected value as a host value, when there is one
    /// @since 0.1.0
    record ValueRejected(
            String path, String reason, @Nullable Object value) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if `path` or `reason` is `null`
        /// @since 0.1.0
        public ValueRejected {
            requireNonNull(path, "path");
            requireNonNull(reason, "reason");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "the value at '" + shown(path) + "' was rejected: " + shown(reason);
        }
    }

    /// A saved host array cannot be restored: the engine no longer declares it or opts it in, a column changed,
    /// or the arrays the host bound are too short. Accepts `drop`.
    ///
    /// @param hostArray the host array's name
    /// @param reason why it cannot be restored
    /// @since 0.1.0
    record HostArrayMismatch(String hostArray, String reason) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public HostArrayMismatch {
            requireNonNull(hostArray, "hostArray");
            requireNonNull(reason, "reason");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "host array '" + shown(hostArray) + "': " + shown(reason);
        }
    }

    /// Saved coroutines run a coroutine function that `is not in the current code`, `has other parameter types`,
    /// `has other parameter names`, `has another result type` or `was edited`: a state or a frame slot they saved
    /// could mean something else now. Asked once per function, the answer applying to every saved coroutine of
    /// it. Accepts `cancel` (they load cancelled, and so do the coroutines waiting for them) and, for `was edited`
    /// only, `reset` (suspended ones restart from the beginning with their saved arguments, on the next tick).
    ///
    /// @param coroutine the coroutine function, by its module and name
    /// @param reason why its saved coroutines cannot go on
    /// @since 0.1.0
    record CoroutineChanged(String coroutine, String reason) implements Mismatch {

        /// Creates the mismatch.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public CoroutineChanged {
            requireNonNull(coroutine, "coroutine");
            requireNonNull(reason, "reason");
        }

        /// Returns the description of this mismatch, as a failure reports it.
        ///
        /// @return the description
        /// @since 0.1.0
        @Override
        public String description() {
            return "coroutine '" + shown(coroutine) + "' " + shown(reason);
        }
    }
}
