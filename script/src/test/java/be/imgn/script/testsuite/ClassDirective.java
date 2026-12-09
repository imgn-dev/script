package be.imgn.script.testsuite;

import be.imgn.script.ClassDeclaration;
import java.lang.reflect.Member;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// `// setup: class FIXTURE [as NAME] [expose m, ...] [hide m, ...] [nullable m, ...] [nonnull m, ...] [nullmarked]
/// [allowerased] [map m: E, ...]` (milestone 3 design 13.1): the file's engine declares the fixture class `fixture`
/// with these options instead of the standard ones.
///
/// @param line the 1-based line of the directive
/// @param fixture the fixture class
/// @param scriptName the name scripts use for the class, or `null` for its simple name
/// @param exposed the members [ClassDeclaration#expose(String...)] narrows the class to; empty for none
/// @param hidden the members [ClassDeclaration#hide(String...)] hides; empty for none
/// @param nullable the members [ClassDeclaration#nullable(String...)] makes nullable; empty for none
/// @param nonNull the members [ClassDeclaration#nonNull(String...)] makes non-null; empty for none
/// @param nullMarked whether [ClassDeclaration#nullMarked()] applies
/// @param allowErasedParameters whether [ClassDeclaration#allowErasedParameters()] applies
/// @param mappings the exceptions mapped to results, in order; empty for none
record ClassDirective(
        int line,
        Class<?> fixture,
        @Nullable String scriptName,
        List<String> exposed,
        List<String> hidden,
        List<String> nullable,
        List<String> nonNull,
        boolean nullMarked,
        boolean allowErasedParameters,
        List<Mapping> mappings) {

    ClassDirective {
        exposed = List.copyOf(exposed);
        hidden = List.copyOf(hidden);
        nullable = List.copyOf(nullable);
        nonNull = List.copyOf(nonNull);
        mappings = List.copyOf(mappings);
    }

    /// Applies the directive's options to `declaration`.
    void configure(ClassDeclaration declaration) {
        if (scriptName != null) {
            declaration.name(scriptName);
        }
        if (!exposed.isEmpty()) {
            declaration.expose(exposed.toArray(String[]::new));
        }
        if (!hidden.isEmpty()) {
            declaration.hide(hidden.toArray(String[]::new));
        }
        if (!nullable.isEmpty()) {
            declaration.nullable(nullable.toArray(String[]::new));
        }
        if (!nonNull.isEmpty()) {
            declaration.nonNull(nonNull.toArray(String[]::new));
        }
        if (nullMarked) {
            declaration.nullMarked();
        }
        if (allowErasedParameters) {
            declaration.allowErasedParameters();
        }
        mappings.forEach(mapping -> mapping.configure(declaration));
    }

    /// An exception type mapped to results for the methods of a name, or for one method or constructor (milestone 3
    /// design 6.2).
    ///
    /// @param name the methods' name, `new` for the constructors
    /// @param member the one method or constructor, or `null` for every overload of `name`
    /// @param exceptionType the exception type mapped
    record Mapping(String name, @Nullable Member member, Class<? extends Exception> exceptionType) {

        /// Applies the mapping to `declaration`.
        void configure(ClassDeclaration declaration) {
            if (member == null) {
                declaration.mapException(name, exceptionType);
            } else {
                declaration.mapException(member, exceptionType);
            }
        }
    }
}
