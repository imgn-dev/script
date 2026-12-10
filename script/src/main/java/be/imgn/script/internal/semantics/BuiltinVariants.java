package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;

/// The variants of the built-in sum types `Option<T>`, `Some(T) | None`, and `Result<T, E>`, `Ok(T) | Err(E)`
/// (milestone 4 design 3.1, 3.2), with their tags (design 7.1); and the variants of every sum type alike, declared
/// or built in, as the layout and the constructions see them.
///
/// `Some`, `Ok` and `Err` have one positional field, named `0` like the first field of a declared positional variant;
/// `None` has none. These fields are made on demand, so two calls give two distinct symbols: they are told apart by
/// name ([BoundExpression.VariantConstruction#fieldIndexOf(FieldSymbol)]).
public final class BuiltinVariants {

    /// The variant of `Option` holding a value.
    public static final String SOME = "Some";

    /// The variant of `Option` holding nothing.
    public static final String NONE = "None";

    /// The variant of `Result` holding a value.
    public static final String OK = "Ok";

    /// The variant of `Result` holding an error.
    public static final String ERR = "Err";

    /// The tag of `Some`.
    public static final int SOME_TAG = 0;

    /// The tag of `None`.
    public static final int NONE_TAG = 1;

    /// The tag of `Ok`.
    public static final int OK_TAG = 0;

    /// The tag of `Err`.
    public static final int ERR_TAG = 1;

    /// The number of variants of `Option` and of `Result`.
    private static final int BUILTIN_VARIANT_COUNT = 2;

    /// The name of the one field of `Some`, `Ok` and `Err`.
    private static final String FIELD_NAME = "0";

    /// The span of the fields of the built-in variants, which no script declares.
    private static final SourceSpan NOT_DECLARED = SourceSpan.emptyAt(0);

    private BuiltinVariants() {}

    /// Returns the number of variants of `type`, a sum type, an `Option` or a `Result`.
    ///
    /// @throws IllegalArgumentException if `type` is none of them
    public static int variantCount(Type type) {
        return switch (type) {
            case SumType(var symbol) -> symbol.variants().size();
            case OptionType _, ResultType _ -> BUILTIN_VARIANT_COUNT;
            default -> throw notASumType(type);
        };
    }

    /// Returns the name of the variant of tag `tag` of `type`, a sum type, an `Option` or a `Result`.
    ///
    /// @throws IllegalArgumentException if `type` is none of them
    public static String nameOf(Type type, int tag) {
        return switch (type) {
            case SumType(var symbol) -> symbol.variants().get(tag).name();
            case OptionType _ -> tag == SOME_TAG ? SOME : NONE;
            case ResultType _ -> tag == OK_TAG ? OK : ERR;
            default -> throw notASumType(type);
        };
    }

    /// Returns the fields of the variant of tag `tag` of `type`, a sum type, an `Option` or a `Result`, in
    /// declaration order: a declared variant's, or the one field `0` of `Some`, `Ok` and `Err`, of type `T` (`E`
    /// for `Err`), and none for `None`.
    ///
    /// @throws IllegalArgumentException if `type` is none of them
    public static List<FieldSymbol> fieldsOf(Type type, int tag) {
        return switch (type) {
            case SumType(var symbol) -> symbol.variants().get(tag).fields();
            case OptionType(var valueType) -> tag == SOME_TAG ? List.of(fieldOf(valueType)) : List.of();
            case ResultType(var valueType, var errorType) -> List.of(fieldOf(tag == OK_TAG ? valueType : errorType));
            default -> throw notASumType(type);
        };
    }

    private static FieldSymbol fieldOf(Type type) {
        return new FieldSymbol(FIELD_NAME, type, NOT_DECLARED);
    }

    private static IllegalArgumentException notASumType(Type type) {
        return new IllegalArgumentException("not a sum type: " + type.displayName());
    }
}
