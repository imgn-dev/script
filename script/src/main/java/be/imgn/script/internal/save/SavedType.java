package be.imgn.script.internal.save;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A type of a save's schema as the file states it (milestone 7 design 4.4), its components referred to by their
/// indices in the schema's type table. Its kind is one of [SaveFormat]'s `TYPE_` constants.
public sealed interface SavedType {

    /// Returns the kind of the type: one of [SaveFormat]'s `TYPE_` constants.
    int kind();

    /// `i32`, `i64`, `f32`, `bool`, `string`, `string?`, `Subscription`, `()` or `Coroutine`: a kind alone.
    ///
    /// @param kind the kind
    record Simple(int kind) implements SavedType {

        private static final Simple[] BY_KIND = {
            new Simple(SaveFormat.TYPE_I32),
            new Simple(SaveFormat.TYPE_F32),
            new Simple(SaveFormat.TYPE_BOOL),
            new Simple(SaveFormat.TYPE_STRING),
            new Simple(SaveFormat.TYPE_NULLABLE_STRING),
        };

        private static final Simple SUBSCRIPTION = new Simple(SaveFormat.TYPE_SUBSCRIPTION);

        private static final Simple UNIT = new Simple(SaveFormat.TYPE_UNIT);

        private static final Simple COROUTINE = new Simple(SaveFormat.TYPE_COROUTINE);

        private static final Simple I64 = new Simple(SaveFormat.TYPE_I64);

        /// Returns the one instance of the simple type of kind `kind`.
        static Simple of(int kind) {
            return switch (kind) {
                case SaveFormat.TYPE_SUBSCRIPTION -> SUBSCRIPTION;
                case SaveFormat.TYPE_UNIT -> UNIT;
                case SaveFormat.TYPE_COROUTINE -> COROUTINE;
                case SaveFormat.TYPE_I64 -> I64;
                default -> BY_KIND[kind];
            };
        }
    }

    /// A Java class: a declared one by its script name, an opaque one by its binary name, never loaded (V6).
    ///
    /// @param kind [SaveFormat#TYPE_DECLARED_CLASS] or [SaveFormat#TYPE_OPAQUE_CLASS]
    /// @param name the script name or the binary name
    /// @param nullable whether the type is the class's nullable form
    record JavaClass(int kind, String name, boolean nullable) implements SavedType {}

    /// A struct: its qualified name and its fields, in field order.
    ///
    /// @param name the qualified name, such as `combat.Damage`, `vec3` or an engine struct's name
    /// @param fields the fields
    record Struct(String name, List<Field> fields) implements SavedType {

        public Struct {
            fields = List.copyOf(fields);
        }

        @Override
        public int kind() {
            return SaveFormat.TYPE_STRUCT;
        }
    }

    /// A sum type: its qualified name and its variants, in variant order: a tag is a variant's index.
    ///
    /// @param name the qualified name
    /// @param variants the variants
    record Sum(String name, List<Variant> variants) implements SavedType {

        public Sum {
            variants = List.copyOf(variants);
        }

        @Override
        public int kind() {
            return SaveFormat.TYPE_SUM;
        }
    }

    /// `Option` of a type: the variants `Some(T)`, tag 0, and `None`, tag 1.
    ///
    /// @param value the index of `T`
    record Option(int value) implements SavedType {

        @Override
        public int kind() {
            return SaveFormat.TYPE_OPTION;
        }
    }

    /// `Result` of two types: the variants `Ok(T)`, tag 0, and `Err(E)`, tag 1.
    ///
    /// @param value the index of `T`
    /// @param error the index of `E`
    record Result(int value, int error) implements SavedType {

        @Override
        public int kind() {
            return SaveFormat.TYPE_RESULT;
        }
    }

    /// `Array`, `List` of an element type.
    ///
    /// @param kind [SaveFormat#TYPE_ARRAY] or [SaveFormat#TYPE_LIST]
    /// @param element the index of the element type
    record Sequence(int kind, int element) implements SavedType {}

    /// `Map` of a key type and a value type.
    ///
    /// @param key the index of the key type
    /// @param value the index of the value type
    record MapOf(int key, int value) implements SavedType {

        @Override
        public int kind() {
            return SaveFormat.TYPE_MAP;
        }
    }

    /// A function type: its parameter types and its result type, if it has one.
    ///
    /// @param parameters the indices of the parameter types
    /// @param result the index of the result type, or [#NO_RESULT]
    record Function(List<Integer> parameters, int result) implements SavedType {

        /// The result of a function type without one.
        public static final int NO_RESULT = -1;

        public Function {
            parameters = List.copyOf(parameters);
        }

        @Override
        public int kind() {
            return SaveFormat.TYPE_FUNCTION;
        }
    }

    /// A field of a struct or of a variant.
    ///
    /// @param name its name; `null` for a positional field, named by its position (`0`, `1`, ...)
    /// @param type the index of its type
    record Field(@Nullable String name, int type) {}

    /// A variant of a sum type.
    ///
    /// @param name its name
    /// @param form [SaveFormat#VARIANT_UNIT], [SaveFormat#VARIANT_POSITIONAL] or [SaveFormat#VARIANT_NAMED]
    /// @param fields its fields, none for a unit variant
    record Variant(String name, int form, List<Field> fields) {

        public Variant {
            fields = List.copyOf(fields);
        }
    }
}
