package be.imgn.script.testsuite;

import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import org.jspecify.annotations.Nullable;

/// One answer of a `// setup: migration ANSWER` directive (milestone 7 design 16.6): the resolution the test
/// host's migration gives the mismatches it names.
///
/// @param line the 1-based line of the directive
/// @param action what the answer does
/// @param target what it answers about: a module variable `m.x`, a type `m.T`, a field `m.T.f`, a variant
///     `m.T.V`, a function `m.f` or an event's path
/// @param replacement the new name of a rename or the function of a rebind, `null` for the other actions
record MigrationAnswer(
        int line, Action action, String target, @Nullable String replacement) {

    /// What an answer does, and the mismatches it answers.
    enum Action {
        /// `drop variable m.x`: a `VariableMissing` is dropped.
        DROP_VARIABLE,
        /// `rename variable m.x to y`: a `VariableMissing` is renamed.
        RENAME_VARIABLE,
        /// `reset variable m.x`: a `VariableTypeChanged` is reset.
        RESET_VARIABLE,
        /// `rename type m.T to U`: a `TypeMissing` is renamed to `m.U`, or to `U` when it names its module.
        RENAME_TYPE,
        /// `rename field m.T.f to g`: a `FieldMissing` is renamed.
        RENAME_FIELD,
        /// `rename variant m.T.V to W`: a `VariantMissing` is renamed.
        RENAME_VARIANT,
        /// `rebind m.f to g`: a `FunctionMissing` is rebound to `m.g`, or to `n.g` written so.
        REBIND,
        /// `rename function m.f to g`: a `FunctionMissing` is renamed.
        RENAME_FUNCTION,
        /// `unavailable m.f`: a `FunctionMissing` or a `LambdaSubstituted` of that function is made
        /// unavailable.
        UNAVAILABLE,
        /// `cancel event e`: an `EventMissing` is cancelled.
        CANCEL_EVENT;

        /// Returns whether an answer of this action may answer `mismatch`.
        boolean answers(Mismatch mismatch) {
            return switch (this) {
                case DROP_VARIABLE, RENAME_VARIABLE -> mismatch instanceof Mismatch.VariableMissing;
                case RESET_VARIABLE -> mismatch instanceof Mismatch.VariableTypeChanged;
                case RENAME_TYPE -> mismatch instanceof Mismatch.TypeMissing;
                case RENAME_FIELD -> mismatch instanceof Mismatch.FieldMissing;
                case RENAME_VARIANT -> mismatch instanceof Mismatch.VariantMissing;
                case REBIND, RENAME_FUNCTION -> mismatch instanceof Mismatch.FunctionMissing;
                case UNAVAILABLE ->
                    mismatch instanceof Mismatch.FunctionMissing || mismatch instanceof Mismatch.LambdaSubstituted;
                case CANCEL_EVENT -> mismatch instanceof Mismatch.EventMissing;
            };
        }
    }

    /// Returns the resolution this answer gives `mismatch`, or `null` if it does not answer it.
    @Nullable
    Resolution answer(Mismatch mismatch) {
        return action.answers(mismatch) && target.equals(subjectOf(mismatch)) ? resolution() : null;
    }

    /// Returns what `mismatch` is about, as an answer names it.
    private static String subjectOf(Mismatch mismatch) {
        return switch (mismatch) {
            case Mismatch.VariableMissing missing -> missing.module() + "." + missing.variable();
            case Mismatch.VariableTypeChanged changed -> changed.module() + "." + changed.variable();
            case Mismatch.TypeMissing missing -> missing.type();
            case Mismatch.FieldMissing missing -> missing.type() + "." + missing.field();
            case Mismatch.VariantMissing missing -> missing.type() + "." + missing.variant();
            case Mismatch.FunctionMissing missing -> missing.function();
            case Mismatch.LambdaSubstituted substituted -> substituted.saved();
            case Mismatch.EventMissing missing -> missing.path();
            default -> "";
        };
    }

    private Resolution resolution() {
        return switch (action) {
            case DROP_VARIABLE -> Resolution.drop();
            case RESET_VARIABLE -> Resolution.reset();
            case RENAME_TYPE -> Resolution.rename(qualified(newName()));
            case RENAME_VARIABLE, RENAME_FIELD, RENAME_VARIANT, RENAME_FUNCTION -> Resolution.rename(newName());
            case REBIND -> rebinding();
            case UNAVAILABLE -> Resolution.unavailable();
            case CANCEL_EVENT -> Resolution.cancel();
        };
    }

    /// Returns the rebind to the function `replacement` names: `g` in the target's module, or `n.g`.
    private Resolution rebinding() {
        var function = qualified(newName());
        var dot = function.lastIndexOf('.');
        return Resolution.rebind(function.substring(0, dot), function.substring(dot + 1));
    }

    /// Returns `name` qualified by the target's module, unless it names a module itself.
    private String qualified(String name) {
        return name.contains(".") ? name : target.substring(0, target.indexOf('.') + 1) + name;
    }

    private String newName() {
        if (replacement == null) {
            throw new IllegalStateException("the answer of line " + line + " has no new name");
        }
        return replacement;
    }
}
