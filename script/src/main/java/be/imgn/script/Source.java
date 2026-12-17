package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.compiler.ModuleNames;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// A named piece of script text, and the name of the module compiled from it.
///
/// The name identifies the source in diagnostics and stack traces (`monsters/skeleton.script:12:5`), and by
/// default names its module after its path: the folders are the first segments of the module name, and the file
/// name without its `.script` extension the last (`monsters/skeleton.script` is the module `monsters.skeleton`,
/// `combat.script` the module `combat`). Both `/` and `\` separate the segments, so a path gives the same module
/// on every platform. Each segment must be an identifier that is not a keyword, and a name that is empty or
/// absolute, or has an empty, `.` or `..` segment, names no module: such a source needs an explicit module name
/// ([#withModuleName(String)]), as do sources whose names are URLs or database keys.
///
/// ```java
/// vm.load(Source.of("monsters/skeleton.script", text));                        // module monsters.skeleton
/// vm.load(Source.of("/home/me/game/skeleton.script", text).withModuleName("monsters.skeleton"));
/// vm.loadAll(Source.allIn(Path.of("scripts")));                                // every script of a folder
/// ```
///
/// Sources are equal when their names, texts and explicit module names are.
///
/// @since 0.1.0
public final class Source {

    private static final String SCRIPT_EXTENSION = ".script";

    private final String name;
    private final String text;

    /// The module name the host gave, or `null` for one derived from the name.
    private final @Nullable String explicitModuleName;

    private Source(String name, String text, @Nullable String explicitModuleName) {
        this.name = name;
        this.text = text;
        this.explicitModuleName = explicitModuleName;
    }

    /// Returns a source with the given name and text, whose module is named after its name.
    ///
    /// @param name the name of the source, typically a file path relative to the folder of the game's scripts
    /// @param text the script text
    /// @return the source
    /// @throws NullPointerException if `name` or `text` is `null`
    /// @since 0.1.0
    public static Source of(String name, String text) {
        requireNonNull(name, "name");
        requireNonNull(text, "text");
        return new Source(name, text, null);
    }

    /// Returns this source with an explicit module name, which replaces the one derived from its name.
    ///
    /// @param moduleName the module's name: identifiers separated by `.`, none of them a keyword, such as
    ///     `combat` or `monsters.skeleton`
    /// @return a source with the same name and text, of the module `moduleName`
    /// @throws NullPointerException if `moduleName` is `null`
    /// @throws IllegalArgumentException if `moduleName` is not a valid module name
    /// @since 0.1.0
    public Source withModuleName(String moduleName) {
        requireNonNull(moduleName, "moduleName");
        if (!ModuleNames.isValid(moduleName)) {
            throw new IllegalArgumentException(ModuleNames.invalidMessage(moduleName));
        }
        return new Source(name, text, moduleName);
    }

    /// Returns the sources of every script under `root`, at any depth: the regular files whose names end with
    /// `.script`, read as UTF-8. Each is named after its path relative to `root`, its segments separated by `/`
    /// whatever the platform (`monsters/skeleton.script`), so it is the module named after that path. Symbolic
    /// links are not followed, and a link to a file is not read. Other files are ignored, and an empty folder
    /// gives an empty list.
    ///
    /// The list is sorted by module name, in the order that orders the modules of a batch that do not import
    /// each other ([Engine#compileAll(List, VmDefinitions)]), so that it does not depend on the order in which
    /// the file system lists files. It serves loading ([Vm#loadAll(List)]), compiling
    /// ([Engine#compileAll(List, VmDefinitions)]) and reloading ([Vm#reload(List)]) alike.
    ///
    /// @param root the folder of the scripts
    /// @return the sources, sorted by module name
    /// @throws NullPointerException if `root` is `null`
    /// @throws IllegalArgumentException if the path of a script relative to `root` gives no module name, because
    ///     a folder or the file name is not an identifier or is a keyword (`my-monsters/skeleton.script`), the
    ///     message naming the path; or if two paths give the same module name, which only a file name holding a
    ///     `\` can (`a\b.script` beside `a/b.script`)
    /// @throws NotDirectoryException if `root` is not a folder
    /// @throws IOException if a folder or a file cannot be read, or a file is not valid UTF-8
    /// @since 0.1.0
    public static List<Source> allIn(Path root) throws IOException {
        requireNonNull(root, "root");
        if (!Files.isDirectory(root)) {
            throw new NotDirectoryException(root.toString());
        }
        var files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && file.getFileName().toString().endsWith(SCRIPT_EXTENSION)) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        var byModuleName = new TreeMap<String, Source>(ModuleNames.ORDER);
        for (var file : files) {
            var segments = new ArrayList<String>();
            root.relativize(file).forEach(segment -> segments.add(segment.toString()));
            var source = of(String.join("/", segments), Files.readString(file));
            // Only a file name holding a `\` (legal on Unix) can name the module of another path.
            var other = byModuleName.put(source.moduleName(), source);
            if (other != null) {
                var names = new TreeSet<>(List.of(other.name(), source.name()));
                throw new IllegalArgumentException("scripts '" + names.first() + "' and '" + names.last()
                        + "' both give the module name '" + source.moduleName() + "'");
            }
        }
        return List.copyOf(byModuleName.values());
    }

    /// Returns the name of the source.
    ///
    /// @return the name, as given to [#of(String, String)]
    /// @since 0.1.0
    public String name() {
        return name;
    }

    /// Returns the script text.
    ///
    /// @return the text
    /// @since 0.1.0
    public String text() {
        return text;
    }

    /// Returns the name of the module compiled from this source: its explicit module name
    /// ([#withModuleName(String)]), or the one derived from its name.
    ///
    /// @return the module name, such as `monsters.skeleton`
    /// @throws IllegalArgumentException if the source has no explicit module name and its name gives none: it is
    ///     empty or absolute, or has an empty, `.` or `..` segment, or one that is not an identifier or is a
    ///     keyword; the message names the source and says why
    /// @since 0.1.0
    public String moduleName() {
        var explicit = explicitModuleName;
        return explicit == null ? ModuleNames.fromSourceName(name) : explicit;
    }

    /// Returns whether `other` is a source with the same name, text and explicit module name.
    ///
    /// @param other the object to compare with
    /// @return whether it is an equal source
    /// @since 0.1.0
    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof Source source
                && name.equals(source.name)
                && text.equals(source.text)
                && Objects.equals(explicitModuleName, source.explicitModuleName);
    }

    /// Returns a hash code of the name, the text and the explicit module name.
    ///
    /// @return the hash code
    /// @since 0.1.0
    @Override
    public int hashCode() {
        return Objects.hash(name, text, explicitModuleName);
    }

    /// Returns the source's name, and its explicit module name if it has one, without its text.
    ///
    /// @return a short description of the source
    /// @since 0.1.0
    @Override
    public String toString() {
        var explicit = explicitModuleName;
        return explicit == null ? "Source[" + name + "]" : "Source[" + name + " as module " + explicit + "]";
    }
}
