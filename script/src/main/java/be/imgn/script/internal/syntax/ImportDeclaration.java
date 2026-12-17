package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// An import of a module (milestone 6 design 6.2), which comes before every other item of the module: `import
/// combat;`, `import monsters.skeleton;`, `import inventory as inv;`, or `from combat import applyDamage, Damage;`.
public sealed interface ImportDeclaration extends TopLevelItem {

    /// Returns the name of the module imported, its segments joined by `.`.
    String moduleName();

    /// Returns where the module's name is written, from its first segment to its last.
    SourceSpan moduleSpan();

    /// `import m;` or `import m as n;`: binds the module itself, under the last segment of its name or `alias`.
    ///
    /// @param moduleName the module's name
    /// @param moduleSpan where it is written
    /// @param lastSegmentSpan where the last segment of its name is written
    /// @param alias the name after `as`, or `null` without one
    /// @param aliasSpan where the alias is written, or `null` without one
    /// @param span the whole declaration, from `import` to its `;`
    record ModuleImport(
            String moduleName,
            SourceSpan moduleSpan,
            SourceSpan lastSegmentSpan,
            @Nullable String alias,
            @Nullable SourceSpan aliasSpan,
            SourceSpan span)
            implements ImportDeclaration {

        /// Returns the name the import binds: the alias, or the last segment of the module's name (`skeleton`
        /// for `monsters.skeleton`).
        public String boundName() {
            var written = alias;
            return written == null ? moduleName.substring(moduleName.lastIndexOf('.') + 1) : written;
        }

        /// Returns where the name the import binds is written.
        public SourceSpan boundNameSpan() {
            var written = aliasSpan;
            return written == null ? lastSegmentSpan : written;
        }
    }

    /// `from m import a, b;`: binds each name to the module's export of that name.
    ///
    /// @param moduleName the module's name
    /// @param moduleSpan where it is written
    /// @param names the names imported, in written order
    /// @param span the whole declaration, from `from` to its `;`
    record FromImport(String moduleName, SourceSpan moduleSpan, List<ImportedName> names, SourceSpan span)
            implements ImportDeclaration {

        public FromImport {
            names = List.copyOf(names);
        }
    }

    /// A name a `from` import binds.
    ///
    /// @param name the name
    /// @param span where it is written
    record ImportedName(String name, SourceSpan span) {}
}
