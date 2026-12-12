package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Finds the current named function, method or operator a saved one binds to (milestone 7 design B1, 9.4, B6):
/// by module and name, or, for a method or operator of a renamed type, by the type's new name and module, an
/// operator's parameter types compared as types rather than as text; and checks the functions a `rename` or a
/// `rebind` answer names. The module initialiser is never the function of a value.
final class NamedFunctions {

    private static final String OPERATOR_MARK = ".operator ";
    private static final char PARAMETERS_START = '(';
    private static final char TYPE_SEPARATOR = '.';

    private final SavedFunctions saved;
    private final CurrentCode code;
    private final TypeMatcher types;
    private final TypeCheck sameType;

    /// The saved named types by name, as the save names them; built on first use. Looked up only.
    private @Nullable Map<String, Integer> savedTypesByName;

    /// The current functions saved ones were renamed to, by module and name. Looked up only.
    private final Set<String> renamedTo = new HashSet<>();

    NamedFunctions(SavedFunctions saved, CurrentCode code, TypeMatcher types, TypeCheck sameType) {
        this.saved = saved;
        this.code = code;
        this.types = types;
        this.sameType = sameType;
    }

    /// Returns the current function the saved named function `function` binds to, of the same type, or `null`.
    ModuleStateSchema.@Nullable NamedFunction find(int function) {
        var entry = saved.entry(function);
        var direct = code.function(saved.moduleOf(entry), entry.name());
        if (direct != null && sameType.same(function, entry.type(), direct.type())) {
            return direct;
        }
        return search(function, true);
    }

    /// Returns the current function named as the saved named function `function`, whatever its type, or `null`.
    ModuleStateSchema.@Nullable NamedFunction namesake(int function) {
        var entry = saved.entry(function);
        var direct = code.function(saved.moduleOf(entry), entry.name());
        return direct != null ? direct : search(function, false);
    }

    /// Returns the first current function of the module of the saved method or operator `function`, once the type
    /// it is defined on is renamed, whose name is its name there (an operator's parameter types left out) and,
    /// if `typed`, whose type is its type; `null` if there is none or `function` is no method or operator.
    private ModuleStateSchema.@Nullable NamedFunction search(int function, boolean typed) {
        var renamed = renamedName(function);
        var module = renamed == null ? null : code.module(renamed[0]);
        if (renamed == null || module == null) {
            return null;
        }
        var savedType = saved.entry(function).type();
        for (var candidate : module.functions()) {
            if (sameName(candidate.identity().name(), renamed[1])
                    && (!typed || sameType.same(function, savedType, candidate.type()))) {
                return candidate;
            }
        }
        return null;
    }

    /// Returns whether the current name `current` is the name `wanted`; an operator's parameter types are left
    /// out, the types being compared as types.
    private static boolean sameName(String current, String wanted) {
        if (!wanted.contains(OPERATOR_MARK)) {
            return current.equals(wanted);
        }
        var start = wanted.indexOf(PARAMETERS_START);
        var prefix = start < 0 ? wanted : wanted.substring(0, start + 1);
        return current.startsWith(prefix);
    }

    /// Returns the current module and name of the saved method or operator `function` (9.4): `{module, name}`,
    /// the type it is defined on renamed if it was; `null` if it is no method or operator.
    private String @Nullable [] renamedName(int function) {
        var entry = saved.entry(function);
        var name = entry.name();
        var dot = name.indexOf(TYPE_SEPARATOR);
        if (dot <= 0) {
            return null;
        }
        var typeIndex = savedTypesByName().get(entry.module() + TYPE_SEPARATOR + name.substring(0, dot));
        var target = typeIndex == null ? null : types.target(typeIndex);
        var current = target == null ? "" : TypeMatcher.currentName(target);
        var split = current.indexOf(TYPE_SEPARATOR);
        if (split <= 0) {
            return new String[] {saved.moduleOf(entry), name};
        }
        return new String[] {current.substring(0, split), current.substring(split + 1) + name.substring(dot)};
    }

    private Map<String, Integer> savedTypesByName() {
        var known = savedTypesByName;
        if (known == null) {
            known = new HashMap<>();
            var savedTypes = types.schema().types();
            for (var index = 0; index < savedTypes.size(); index++) {
                if (SavedTypes.isNamed(savedTypes.get(index))) {
                    known.putIfAbsent(SavedTypes.nameOf(savedTypes.get(index)), index);
                }
            }
            savedTypesByName = known;
        }
        return known;
    }

    /// Returns why the saved named function `function` cannot be renamed to the current function `name` of its
    /// module, or `null` if it can: the function must exist, be no module initialiser, have the same type, and
    /// be neither a function the save also has nor one another function was renamed to (9.4).
    @Nullable
    String renameRefusal(int function, String name) {
        var entry = saved.entry(function);
        var module = saved.moduleOf(entry);
        var current = code.function(module, name);
        if (isInitializer(name)) {
            return "names the module initialiser";
        }
        if (current == null) {
            return "names no function of module '" + module + "'";
        }
        if (savedHas(module, name) || renamedTo.contains(FunctionBinding.key(module, name))) {
            return "names a function the save also has, or one another function is renamed to";
        }
        return sameType.same(function, entry.type(), current.type()) ? null : "names a function of another type";
    }

    /// Records that a saved function was renamed to the current function `name` of the module of `function`.
    void markRenamed(int function, String name) {
        renamedTo.add(FunctionBinding.key(saved.moduleOf(saved.entry(function)), name));
    }

    /// Returns the current function `name` of the module of the saved function `function`, or `null`.
    ModuleStateSchema.@Nullable NamedFunction current(int function, String name) {
        return code.function(saved.moduleOf(saved.entry(function)), name);
    }

    /// Returns why the values of the saved function `function` cannot be rebound to the named function `name` of
    /// the current module `module`, or `null` if they can: the function must exist, be no module initialiser,
    /// and, if values hold `function` (`valued`), have exactly its type (B6, B7). A function no value holds,
    /// asked about as the enclosing function of saved lambdas, has nothing to rebind: those lambdas are asked
    /// about themselves.
    @Nullable
    String rebindRefusal(int function, String module, String name, boolean valued) {
        if (code.module(module) == null) {
            return "names no module of the current code";
        }
        if (isInitializer(name)) {
            return "names the module initialiser";
        }
        var current = code.function(module, name);
        if (current == null) {
            return "names no function of module '" + module + "'";
        }
        var type = saved.entry(function).type();
        return !valued || sameType.same(function, type, current.type()) ? null : "names a function of another type";
    }

    private boolean savedHas(String module, String name) {
        var functions = types.schema().functions();
        for (var function = 0; function < functions.size(); function++) {
            var entry = functions.get(function);
            if (entry.kind() == SaveFormat.FUNCTION_NAMED
                    && entry.name().equals(name)
                    && saved.moduleOf(entry).equals(module)) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether `name` is the module initialiser's, which encloses top-level lambdas but is never the
    /// function of a value.
    static boolean isInitializer(String name) {
        return name.equals(ScriptStacks.INITIALIZER_FUNCTION_NAME);
    }

    /// Compares the saved type `savedType` of the saved function `function` with the current type `current`.
    @FunctionalInterface
    interface TypeCheck {
        boolean same(int function, int savedType, Type current);
    }
}
