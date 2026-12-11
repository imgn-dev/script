package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A type as written in a script (milestone 4 design 1.1): a name with optional type arguments, followed by `?`
/// when the type is nullable (`string?`, `Option<i32>`), the empty type `()`, or a function type (milestone 6
/// design 1.1).
public sealed interface TypeSyntax {

    /// Returns where the type is written.
    SourceSpan span();

    /// A named type: `i32`, `Monster?`, `Option<Option<i32>>`, or a type of an imported module named through the
    /// module, `inv.Slot` (milestone 6 design 6.2).
    ///
    /// @param module the name of the module before the `.`, `null` for a type named alone
    /// @param name the type's name
    /// @param arguments the type arguments between `<` and `>`, empty without them
    /// @param nullable whether `?` follows the type
    /// @param span where the type is written, from its module or name to its `>` or `?`
    record Named(@Nullable String module, String name, List<TypeSyntax> arguments, boolean nullable, SourceSpan span)
            implements TypeSyntax {

        public Named {
            arguments = List.copyOf(arguments);
        }

        /// Returns a type written as a single name, without type arguments nor `?`.
        public static Named of(String name, SourceSpan span) {
            return new Named(null, name, List.of(), false, span);
        }

        /// Returns a type written as `module.name`, without type arguments nor `?`.
        public static Named qualified(String module, String name, SourceSpan span) {
            return new Named(module, name, List.of(), false, span);
        }

        /// Returns the name as written, with its module: `inv.Slot`.
        public String writtenName() {
            var qualifier = module;
            return qualifier == null ? name : qualifier + "." + name;
        }
    }

    /// The empty type `()` (milestone 4 design 3.7).
    ///
    /// @param span where `()` is written
    record Empty(SourceSpan span) implements TypeSyntax {}

    /// A function type (milestone 6 design 1.1): `fn(i32, i32) -> bool`, `fn(Enemy)`, `fn()`. Its `->` binds to
    /// the right, so `fn(i32) -> fn(i32) -> i32` returns a function.
    ///
    /// @param parameters the parameter types, in order
    /// @param result the result type after `->`, `null` for a function without a result
    /// @param nullable whether `?` follows the `)` of the parameters, which no function type can be (E0253)
    /// @param span where the type is written, from `fn` to the end of its result, `?` or `)`
    record Function(List<TypeSyntax> parameters, @Nullable TypeSyntax result, boolean nullable, SourceSpan span)
            implements TypeSyntax {

        public Function {
            parameters = List.copyOf(parameters);
        }
    }
}
