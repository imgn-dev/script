package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Resolves the path of a pattern that takes a value apart, against the type of the value it matches, to the struct
/// or the variant it names (milestone 4 design 4.2, "Names and variants", "Qualified paths", "Fields"), and checks
/// that the pattern is written in the form of what it names (E0278).
///
/// A single name is a variant of the expected sum type, a built-in variant (`Some`, `None`, `Ok`, `Err`, which match
/// an `Option` or a `Result` only), or a struct; a longer path is a sum type followed by one of its variants. A path
/// that names neither a struct nor a sum type is reported as an unknown type (E0229), as type patterns do, except a
/// single name in parentheses that names nothing, which is taken for a variant of another type (E0210).
final class PatternPaths {

    /// How a type mismatch names the type that `Some` and `None` match: an `Option` of any value type.
    private static final String OPTION_TYPE_NAME = "Option<_>";

    /// How a type mismatch names the type that `Ok` and `Err` match: a `Result` of any value and error types.
    private static final String RESULT_TYPE_NAME = "Result<_, _>";

    private final BindingContext context;

    PatternPaths(BindingContext context) {
        this.context = context;
    }

    /// Returns what `path`, written at `span` in the form `form`, names on a value of type `expected`; or `null`
    /// after reporting that it names nothing there, or that what it names has another form (E0278). A value of the
    /// error type, or a type with an error, gives `null` silently.
    @Nullable
    Target resolve(List<String> path, VariantForm form, Type expected, SourceSpan span) {
        if (expected.isError()) {
            return null;
        }
        var target = path.size() == 1
                ? resolveName(path.getFirst(), form, expected, span)
                : resolveQualified(path, expected, span);
        if (target == null || !hasForm(target, form, span)) {
            return null;
        }
        return target;
    }

    /// Resolves a path of one name, `name`.
    private @Nullable Target resolveName(String name, VariantForm form, Type expected, SourceSpan span) {
        if (VariantBinder.isBuiltinVariant(name)) {
            return builtinVariant(name, expected, span);
        }
        if (expected instanceof SumType(var sum) && sum.variant(name) != null) {
            return variantOf(sum, name, name, span);
        }
        return resolveOtherName(name, form, expected, span);
    }

    /// Resolves a path of one name, `name`, that names no variant of the expected type: a struct, or nothing that
    /// matches it.
    private @Nullable Target resolveOtherName(String name, VariantForm form, Type expected, SourceSpan span) {
        var symbol = context.scope().lookup(name);
        if (symbol instanceof StructSymbol struct) {
            return structTarget(struct, expected, span);
        }
        if (expected instanceof SumType(var sum)) {
            return variantOf(sum, name, name, span);
        }
        if (symbol instanceof SumTypeSymbol || (form != VariantForm.NAMED && !namesType(name))) {
            reportMismatch(name, expected, span);
        } else {
            context.report(DiagnosticCode.UNKNOWN_TYPE, span, name);
        }
        return null;
    }

    /// Resolves a path of two or more names: a sum type and one of its variants.
    private @Nullable Target resolveQualified(List<String> path, Type expected, SourceSpan span) {
        var typeName = String.join(".", path.subList(0, path.size() - 1));
        if (!(context.scope().lookup(typeName) instanceof SumTypeSymbol sum)) {
            context.report(DiagnosticCode.UNKNOWN_TYPE, span, typeName);
            return null;
        }
        if (isErroneous(sum, span)) {
            return null;
        }
        if (!expected.equals(sum.type())) {
            reportMismatch(typeName, expected, span);
            return null;
        }
        return variantOf(sum, path.getLast(), String.join(".", path), span);
    }

    /// Returns the built-in variant `name` of `expected`, which must be an `Option` for `Some` and `None` and a
    /// `Result` for `Ok` and `Err` (E0210).
    private @Nullable Target builtinVariant(String name, Type expected, SourceSpan span) {
        var ofOption = name.equals(BuiltinVariants.SOME) || name.equals(BuiltinVariants.NONE);
        if (ofOption ? !(expected instanceof OptionType) : !(expected instanceof ResultType)) {
            reportMismatch(ofOption ? OPTION_TYPE_NAME : RESULT_TYPE_NAME, expected, span);
            return null;
        }
        var tag = switch (name) {
            case BuiltinVariants.SOME -> BuiltinVariants.SOME_TAG;
            case BuiltinVariants.NONE -> BuiltinVariants.NONE_TAG;
            case BuiltinVariants.OK -> BuiltinVariants.OK_TAG;
            default -> BuiltinVariants.ERR_TAG;
        };
        var form = name.equals(BuiltinVariants.NONE) ? VariantForm.UNIT : VariantForm.POSITIONAL;
        return new Target(expected, tag, form, BuiltinVariants.fieldsOf(expected, tag), name);
    }

    /// Returns the variant `variantName` of `sum`, written `written`, or `null` after reporting that there is none
    /// (E0230).
    private @Nullable Target variantOf(SumTypeSymbol sum, String variantName, String written, SourceSpan span) {
        var variant = sum.variant(variantName);
        if (variant == null) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, span, sum.name(), variantName);
            return null;
        }
        return new Target(sum.type(), variant.tag(), variant.form(), variant.fields(), written);
    }

    /// Returns the struct `struct`, which a value of type `expected` must be (E0210); a struct with an error gives
    /// `null` silently.
    private @Nullable Target structTarget(StructSymbol struct, Type expected, SourceSpan span) {
        if (isErroneous(struct, span)) {
            return null;
        }
        if (!expected.equals(struct.type())) {
            reportMismatch(struct.name(), expected, span);
            return null;
        }
        return new Target(struct.type(), 0, VariantForm.NAMED, struct.fields(), struct.name());
    }

    /// Returns whether `target` has the form `form`, or reports that it has another (E0278): a struct has named
    /// fields, and its pattern is written with braces.
    private boolean hasForm(Target target, VariantForm form, SourceSpan span) {
        if (target.form() == form) {
            return true;
        }
        if (target.type() instanceof StructType) {
            context.report(
                    DiagnosticCode.WRONG_CONSTRUCTOR_FORM,
                    span,
                    "'" + target.path() + "' is a struct",
                    target.path() + VariantBinder.writtenForm(VariantForm.NAMED));
        } else {
            context.report(
                    DiagnosticCode.WRONG_CONSTRUCTOR_FORM,
                    span,
                    "variant '" + BuiltinVariants.nameOf(target.type(), target.tag()) + "' has "
                            + VariantBinder.fieldsDescription(target.form()),
                    target.path() + VariantBinder.writtenForm(target.form()));
        }
        return false;
    }

    /// Returns whether `symbol`, a type of the module, is erroneous: its name resolves to the error type.
    private boolean isErroneous(TypeSymbol symbol, SourceSpan span) {
        return context.resolveType(TypeSyntax.Named.of(symbol.name(), span)).isError();
    }

    /// Returns whether `name` names a type: a type of the module, a declared class or a built-in type.
    private boolean namesType(String name) {
        var predeclared = PredeclaredNames.lookup(name);
        return context.scope().lookup(name) instanceof TypeSymbol
                || context.globalClass(name) != null
                || (predeclared != null && predeclared.kind() == NameKind.TYPE);
    }

    /// Reports a pattern of the type named `patternType` on a value of type `expected` (E0210, the pattern's type
    /// first).
    private void reportMismatch(String patternType, Type expected, SourceSpan span) {
        context.report(DiagnosticCode.TYPE_MISMATCH, span, patternType, expected.displayName());
    }

    /// What the path of a pattern names: a struct, or a variant of a sum type, an `Option` or a `Result`.
    ///
    /// @param type the struct, or the type whose variant it is
    /// @param tag the variant's tag; `0` for a struct
    /// @param form the form of the variant's fields; [VariantForm#NAMED] for a struct
    /// @param fields the fields, in declaration order
    /// @param path the path as written, which diagnostics show
    record Target(Type type, int tag, VariantForm form, List<FieldSymbol> fields, String path) {

        Target {
            fields = List.copyOf(fields);
        }
    }
}
