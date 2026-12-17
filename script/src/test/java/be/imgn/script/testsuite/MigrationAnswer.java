package be.imgn.script.testsuite;

import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// One answer of a `// setup: migration ANSWER` directive (milestone 7 design 16.6): the resolution the test
/// host's migration gives the mismatches it names.
///
/// @param line the 1-based line of the directive
/// @param action what the answer does
/// @param target what it answers about: a module `m`, a module variable `m.x`, a host variable's path, a type
///     `m.T`, a field `m.T.f`, a variant `m.T.V`, a function `m.f` or a lambda as its mismatch names it, an
///     event's path, a codec, an enum constant `E.C`, the path of a rejected value, a host array or a coroutine
///     function `m.f`
/// @param argument the new name of a rename, the function of a rebind, the converter of a convert or the value of
///     a replace, as written; `null` for the other actions
record MigrationAnswer(
        int line, Action action, String target, @Nullable String argument) {

    /// How an answer is written after its words and its target.
    enum Form {
        /// `WORDS TARGET`.
        TARGET,
        /// `WORDS TARGET to NAME`.
        RENAME,
        /// `WORDS TARGET by CONVERTER`.
        CONVERT,
        /// `WORDS TARGET with VALUE`.
        REPLACE
    }

    /// What an answer does, and the mismatches it answers.
    enum Action {
        /// `drop module m`: a `ModuleMissing` is dropped.
        DROP_MODULE("drop module", Form.TARGET, Mismatch.ModuleMissing.class),
        /// `rename module m to n`: a `ModuleMissing` is renamed.
        RENAME_MODULE("rename module", Form.RENAME, Mismatch.ModuleMissing.class),
        /// `drop variable m.x`: a `VariableMissing` is dropped.
        DROP_VARIABLE("drop variable", Form.TARGET, Mismatch.VariableMissing.class),
        /// `rename variable m.x to y`: a `VariableMissing` is renamed.
        RENAME_VARIABLE("rename variable", Form.RENAME, Mismatch.VariableMissing.class),
        /// `reset variable m.x`: a `VariableTypeChanged` is reset.
        RESET_VARIABLE("reset variable", Form.TARGET, Mismatch.VariableTypeChanged.class),
        /// `convert variable m.x by C`: a `VariableTypeChanged` is converted by the converter `C`.
        CONVERT_VARIABLE("convert variable", Form.CONVERT, Mismatch.VariableTypeChanged.class),
        /// `drop host variable p`: a `HostVariableMissing` is dropped.
        DROP_HOST_VARIABLE("drop host variable", Form.TARGET, Mismatch.HostVariableMissing.class),
        /// `rename host variable p to q`: a `HostVariableMissing` is renamed to the path `q`.
        RENAME_HOST_VARIABLE("rename host variable", Form.RENAME, Mismatch.HostVariableMissing.class),
        /// `reset host variable p`: a `HostVariableTypeChanged` is reset.
        RESET_HOST_VARIABLE("reset host variable", Form.TARGET, Mismatch.HostVariableTypeChanged.class),
        /// `convert host variable p by C`: a `HostVariableTypeChanged` is converted.
        CONVERT_HOST_VARIABLE("convert host variable", Form.CONVERT, Mismatch.HostVariableTypeChanged.class),
        /// `drop type m.T`: a `TypeMissing` is dropped: the type is gone.
        DROP_TYPE("drop type", Form.TARGET, Mismatch.TypeMissing.class),
        /// `rename type m.T to U`: a `TypeMissing` is renamed to `m.U`, or to `U` when it names its module.
        RENAME_TYPE("rename type", Form.RENAME, Mismatch.TypeMissing.class),
        /// `drop field m.T.f`: a `FieldMissing` is dropped.
        DROP_FIELD("drop field", Form.TARGET, Mismatch.FieldMissing.class),
        /// `rename field m.T.f to g`: a `FieldMissing` is renamed.
        RENAME_FIELD("rename field", Form.RENAME, Mismatch.FieldMissing.class),
        /// `replace field m.T.f with VALUE`: a `FieldAdded` takes the value.
        REPLACE_FIELD("replace field", Form.REPLACE, Mismatch.FieldAdded.class),
        /// `reset field m.T.f`: a `FieldTypeChanged` is reset.
        RESET_FIELD("reset field", Form.TARGET, Mismatch.FieldTypeChanged.class),
        /// `convert field m.T.f by C`: a `FieldTypeChanged` is converted.
        CONVERT_FIELD("convert field", Form.CONVERT, Mismatch.FieldTypeChanged.class),
        /// `rename variant m.T.V to W`: a `VariantMissing` is renamed.
        RENAME_VARIANT("rename variant", Form.RENAME, Mismatch.VariantMissing.class),
        /// `rebind m.f to g`: a `FunctionMissing` is rebound to `m.g`, or to `n.g` written so.
        REBIND("rebind", Form.RENAME, Mismatch.FunctionMissing.class),
        /// `rename function m.f to g`: a `FunctionMissing` is renamed.
        RENAME_FUNCTION("rename function", Form.RENAME, Mismatch.FunctionMissing.class),
        /// `unavailable m.f`: a `FunctionMissing` or a `LambdaSubstituted` of that function is made
        /// unavailable.
        UNAVAILABLE("unavailable", Form.TARGET, Mismatch.FunctionMissing.class),
        /// `cancel function m.f`: a `FunctionMissing` is cancelled, with the subscriptions its values handle.
        CANCEL_FUNCTION("cancel function", Form.TARGET, Mismatch.FunctionMissing.class),
        /// `accept m.f.<lambda>#1`: a `LambdaSubstituted` is accepted, unique or not.
        ACCEPT("accept", Form.TARGET, Mismatch.LambdaSubstituted.class),
        /// `cancel event e`: an `EventMissing` is cancelled.
        CANCEL_EVENT("cancel event", Form.TARGET, Mismatch.EventMissing.class),
        /// `rename event e to f`: an `EventMissing` is renamed to the path `f`.
        RENAME_EVENT("rename event", Form.RENAME, Mismatch.EventMissing.class),
        /// `replace codec C with VALUE`: a `CodecMissing`'s values take the value.
        REPLACE_CODEC("replace codec", Form.REPLACE, Mismatch.CodecMissing.class),
        /// `replace enum E.C with VALUE`: an `EnumConstantMissing`'s values take the value.
        REPLACE_ENUM("replace enum", Form.REPLACE, Mismatch.EnumConstantMissing.class),
        /// `drop value PATH`: a `ValueRejected` at the path is dropped: the later of two colliding map entries.
        DROP_VALUE("drop value", Form.TARGET, Mismatch.ValueRejected.class),
        /// `replace value PATH with VALUE`: a `ValueRejected` at the path takes the value.
        REPLACE_VALUE("replace value", Form.REPLACE, Mismatch.ValueRejected.class),
        /// `drop host array h`: a `HostArrayMismatch` is dropped.
        DROP_HOST_ARRAY("drop host array", Form.TARGET, Mismatch.HostArrayMismatch.class),
        /// `cancel coroutine m.f`: a `CoroutineChanged` is cancelled: its coroutines load cancelled.
        CANCEL_COROUTINE("cancel coroutine", Form.TARGET, Mismatch.CoroutineChanged.class),
        /// `reset coroutine m.f`: a `CoroutineChanged` is reset: its suspended coroutines restart.
        RESET_COROUTINE("reset coroutine", Form.TARGET, Mismatch.CoroutineChanged.class);

        private final String words;
        private final Form form;
        private final Class<? extends Mismatch> answered;

        Action(String words, Form form, Class<? extends Mismatch> answered) {
            this.words = words;
            this.form = form;
            this.answered = answered;
        }

        /// Returns the words the answer starts with.
        String words() {
            return words;
        }

        /// Returns how the answer is written after its words.
        Form form() {
            return form;
        }

        /// Returns whether an answer of this action may answer `mismatch`.
        boolean answers(Mismatch mismatch) {
            return answered.isInstance(mismatch)
                    || (this == UNAVAILABLE && mismatch instanceof Mismatch.LambdaSubstituted);
        }
    }

    /// Returns the resolution this answer gives `mismatch`, or `null` if it does not answer it.
    @Nullable
    Resolution answer(Mismatch mismatch) {
        return action.answers(mismatch) && target.equals(subjectOf(mismatch)) ? resolution() : null;
    }

    /// Returns the resolution this answer gives the mismatches it answers.
    ///
    /// @throws TestScriptException if its converter or its value is unknown
    Resolution resolution() {
        return switch (action) {
            case DROP_MODULE, DROP_VARIABLE, DROP_HOST_VARIABLE, DROP_TYPE, DROP_FIELD, DROP_VALUE, DROP_HOST_ARRAY ->
                Resolution.drop();
            case RESET_VARIABLE, RESET_HOST_VARIABLE, RESET_FIELD, RESET_COROUTINE -> Resolution.reset();
            case RENAME_TYPE -> Resolution.rename(qualified(requiredArgument()));
            case RENAME_MODULE,
                    RENAME_VARIABLE,
                    RENAME_HOST_VARIABLE,
                    RENAME_FIELD,
                    RENAME_VARIANT,
                    RENAME_FUNCTION,
                    RENAME_EVENT -> Resolution.rename(requiredArgument());
            case CONVERT_VARIABLE, CONVERT_HOST_VARIABLE, CONVERT_FIELD -> Resolution.convert(converter());
            case REPLACE_FIELD, REPLACE_CODEC, REPLACE_ENUM, REPLACE_VALUE ->
                Resolution.replace(AnswerValues.valueOf(requiredArgument(), line));
            case REBIND -> rebinding();
            case UNAVAILABLE -> Resolution.unavailable();
            case CANCEL_FUNCTION, CANCEL_EVENT, CANCEL_COROUTINE -> Resolution.cancel();
            case ACCEPT -> Resolution.accept();
        };
    }

    /// Returns what `mismatch` is about, as an answer names it.
    private static String subjectOf(Mismatch mismatch) {
        return switch (mismatch) {
            case Mismatch.ModuleMissing _,
                    Mismatch.VariableMissing _,
                    Mismatch.VariableTypeChanged _,
                    Mismatch.HostVariableMissing _,
                    Mismatch.HostVariableTypeChanged _ -> holderOf(mismatch);
            case Mismatch.TypeMissing _,
                    Mismatch.FieldMissing _,
                    Mismatch.FieldAdded _,
                    Mismatch.FieldTypeChanged _,
                    Mismatch.VariantMissing _ -> typeElementOf(mismatch);
            case Mismatch.FunctionMissing missing -> missing.function();
            case Mismatch.LambdaSubstituted substituted -> substituted.saved();
            case Mismatch.EventMissing missing -> missing.path();
            case Mismatch.CodecMissing missing -> missing.codec();
            case Mismatch.EnumConstantMissing missing -> missing.enumClass() + "." + missing.constant();
            case Mismatch.ValueRejected rejected -> rejected.path();
            case Mismatch.HostArrayMismatch mismatched -> mismatched.hostArray();
            case Mismatch.CoroutineChanged changed -> changed.coroutine();
        };
    }

    /// Returns the module, the module variable `m.x` or the host variable's path `mismatch` is about.
    private static String holderOf(Mismatch mismatch) {
        return switch (mismatch) {
            case Mismatch.ModuleMissing missing -> missing.module();
            case Mismatch.VariableMissing missing -> missing.module() + "." + missing.variable();
            case Mismatch.VariableTypeChanged changed -> changed.module() + "." + changed.variable();
            case Mismatch.HostVariableMissing missing -> missing.path();
            case Mismatch.HostVariableTypeChanged changed -> changed.path();
            default -> throw new IllegalArgumentException("not a mismatch of a holder: " + mismatch);
        };
    }

    /// Returns the type `m.T`, its field `m.T.f` or its variant `m.T.V` `mismatch` is about.
    private static String typeElementOf(Mismatch mismatch) {
        return switch (mismatch) {
            case Mismatch.TypeMissing missing -> missing.type();
            case Mismatch.FieldMissing missing -> missing.type() + "." + missing.field();
            case Mismatch.FieldAdded added -> added.type() + "." + added.field();
            case Mismatch.FieldTypeChanged changed -> changed.type() + "." + changed.field();
            case Mismatch.VariantMissing missing -> missing.type() + "." + missing.variant();
            default -> throw new IllegalArgumentException("not a mismatch of a type: " + mismatch);
        };
    }

    /// Returns the converter `argument` names (README, "Migration answers").
    private Function<@Nullable Object, @Nullable Object> converter() {
        return AnswerValues.converterOf(requiredArgument(), line);
    }

    /// Returns the rebind to the function `argument` names: `g` in the target's module, or `n.g`.
    private Resolution rebinding() {
        var function = qualified(requiredArgument());
        var dot = function.lastIndexOf('.');
        return Resolution.rebind(function.substring(0, dot), function.substring(dot + 1));
    }

    /// Returns `name` qualified by the target's module, unless it names a module itself.
    private String qualified(String name) {
        return name.contains(".") ? name : target.substring(0, target.indexOf('.') + 1) + name;
    }

    private String requiredArgument() {
        if (argument == null) {
            throw new IllegalStateException("the answer of line " + line + " has no argument");
        }
        return argument;
    }
}
