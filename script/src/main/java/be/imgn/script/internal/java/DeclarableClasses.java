package be.imgn.script.internal.java;

import be.imgn.script.Engine;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.Linkage;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The checks on a class that a host declares on an engine (milestone 3 design 1.2), each failing with an
/// [IllegalArgumentException] that says why.
///
/// [#requireNamable(Class)] rejects the classes that can never be declared, whatever the engine: those a host API
/// token of a class type cannot stand for. [#requireDeclarable(Class, ExportCheck, List)] adds what a
/// declaration needs: a class, interface, enum or record that script code can reach, as a public type or through a
/// lookup the host gives, and that is not a class of the script library itself.
public final class DeclarableClasses {

    /// The package of the runtime library, which the engine exports to each script class loader only as it
    /// creates it, so that the export check would reject its classes.
    private static final String RUNTIME_SUPPORT_PACKAGE = Linkage.class.getPackageName();

    /// The library's exported package.
    private static final String API_PACKAGE = Engine.class.getPackageName();

    /// The library's internal package, whose subpackages are internal too.
    private static final String INTERNAL_PACKAGE = ApiAccess.class.getPackageName();

    /// Where the library's own classes come from: its jar, its class directory or its module in a run-time image.
    private static final @Nullable String LIBRARY_LOCATION = codeSourceLocation(DeclarableClasses.class);

    private static final Set<Class<?>> BOXED_CLASSES = Set.of(
            Integer.class,
            Float.class,
            Boolean.class,
            Long.class,
            Double.class,
            Short.class,
            Byte.class,
            Character.class,
            Void.class);

    private DeclarableClasses() {}

    /// Which classes a declaration may name although their package is not exported to script class loaders or they
    /// are classes of the script library.
    public enum ExportCheck {

        /// None: the rule of the public API.
        EVERY_CLASS,

        /// The classes of the runtime library: the rule of the engine the runtime warm-up declares its own class
        /// on (milestone 3 design 10).
        EXCEPT_RUNTIME_SUPPORT
    }

    /// Checks that `type` is a class that may be declared on some engine: not a primitive type, `void`, an array,
    /// [String], a boxed primitive class, [Object] nor a forbidden type ([ForbiddenTypes]).
    ///
    /// @throws IllegalArgumentException if it is one of those
    public static void requireNamable(Class<?> type) {
        var reason = whyNotNamable(type);
        if (reason != null) {
            throw cannotDeclare(type, reason);
        }
    }

    /// Checks that `type` may be declared: [#requireNamable(Class)], a named class, interface, enum or record that
    /// is not a class of the script library, unless `exportCheck` allows it, and either public, top level or nested
    /// in public classes, of a package exported to script class loaders, or accessible to one of `lookups`, which
    /// then opens it to scripts ([HostLookups#find]).
    ///
    /// @throws IllegalArgumentException if it may not
    public static void requireDeclarable(Class<?> type, ExportCheck exportCheck, List<MethodHandles.Lookup> lookups) {
        requireNamable(type);
        var reason = whyNotNamed(type);
        if (reason != null) {
            throw cannotDeclare(type, reason);
        }
        reason = whyNotPublic(type);
        if (reason == null && !ProbeModule.isExportedToScripts(type) && !isExempt(type, exportCheck)) {
            reason = "its module " + type.getModule().getName() + " does not export its package "
                    + type.getPackageName() + " to the unnamed modules of script class loaders";
        }
        if (reason != null && HostLookups.find(lookups, type) == null) {
            throw cannotDeclare(type, reason + HostLookups.noLookupReason(lookups));
        }
        if (isLibraryClass(type) && !isExempt(type, exportCheck)) {
            throw cannotDeclare(type, "it is a class of the script library");
        }
    }

    /// Returns why no codec may be registered for `type` (milestone 7 design 8.1, K1): it is a primitive type,
    /// [String], a boxed primitive class or a forbidden type, whose values are no Java objects of VM state or
    /// must not be built from a save; `null` if one may.
    public static @Nullable String whyNoCodec(Class<?> type) {
        String reason = null;
        if (type.isPrimitive()) {
            reason = "it is a primitive type";
        } else if (type == String.class) {
            reason = "it is the script type 'string'";
        } else if (BOXED_CLASSES.contains(type)) {
            reason = "it is a boxed primitive class";
        } else if (ForbiddenTypes.isForbidden(type)) {
            reason = "it leads to reflection, class loading or method handles";
        }
        return reason;
    }

    private static @Nullable String whyNotNamable(Class<?> type) {
        String reason = null;
        if (type.isPrimitive()) {
            reason = "it is a primitive type";
        } else if (type.isArray()) {
            reason = "it is an array type";
        } else if (type == String.class) {
            reason = "it is the script type 'string'";
        } else if (BOXED_CLASSES.contains(type)) {
            reason = "it is a boxed primitive class";
        } else if (type == Object.class) {
            reason = "its members would be members of every declared class";
        } else if (ForbiddenTypes.isForbidden(type)) {
            reason = "it leads to reflection, class loading or method handles";
        }
        return reason;
    }

    private static @Nullable String whyNotNamed(Class<?> type) {
        if (type.isAnnotation()) {
            return "it is an annotation interface";
        }
        if (type.isHidden() || type.isAnonymousClass() || type.isLocalClass()) {
            return "it has no name that code outside it can use";
        }
        return null;
    }

    private static @Nullable String whyNotPublic(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getEnclosingClass()) {
            if (!Modifier.isPublic(current.getModifiers())) {
                return current == type
                        ? "it is not public"
                        : "its enclosing class " + current.getName() + " is not public";
            }
        }
        return null;
    }

    /// Returns whether `packageName` is a package of the script library: its exported package or its internal
    /// one and their subpackages. The packages of the examples, benchmarks and test suite
    /// (`be.imgn.script.examples` and so on) are not.
    static boolean isLibraryPackage(String packageName) {
        return packageName.equals(API_PACKAGE)
                || packageName.equals(INTERNAL_PACKAGE)
                || packageName.startsWith(INTERNAL_PACKAGE + ".");
    }

    /// Returns whether `type` is a class of the script library: of one of its packages and from the library's own
    /// code source. The code source tells the library's classes from test classes compiled into its packages, and
    /// from copies of its classes that another class loader defines; whether the library is a named module or on
    /// the class path does not matter.
    private static boolean isLibraryClass(Class<?> type) {
        return isLibraryPackage(type.getPackageName()) && Objects.equals(codeSourceLocation(type), LIBRARY_LOCATION);
    }

    private static @Nullable String codeSourceLocation(Class<?> type) {
        var codeSource = type.getProtectionDomain().getCodeSource();
        var location = codeSource == null ? null : codeSource.getLocation();
        return location == null ? null : location.toExternalForm();
    }

    private static boolean isExempt(Class<?> type, ExportCheck exportCheck) {
        return exportCheck == ExportCheck.EXCEPT_RUNTIME_SUPPORT
                && type.getPackageName().equals(RUNTIME_SUPPORT_PACKAGE);
    }

    private static IllegalArgumentException cannotDeclare(Class<?> type, String reason) {
        return new IllegalArgumentException("cannot declare " + type.getName() + ": " + reason);
    }
}
