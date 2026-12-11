package be.imgn.script.internal.semantics;

import java.util.function.Supplier;

/// The module whose compilation runs on the current thread, which decides how types are named (milestone 6 design
/// 6.2): a type of another module is named with its module, `combat.Damage`, so that two types of the same name
/// from two modules never read alike, while the module's own types keep their plain names, as they do in
/// messages outside a compilation. Types are shared between the modules that import them, so the name cannot be
/// stored with the type; the compilation scopes it instead.
public final class CompilingModule {

    private static final ScopedValue<String> NAME = ScopedValue.newInstance();

    /// The name bound outside every module: no module has it, since a module's name is an identifier.
    private static final String NO_MODULE = "";

    private CompilingModule() {}

    /// Returns what `work` returns, run as the compilation of the module `moduleName`.
    public static <T> T compile(String moduleName, Supplier<T> work) {
        return ScopedValue.where(NAME, moduleName).call(work::get);
    }

    /// Returns the name of `type` as seen from outside every module, where each type of a module is named with its
    /// module: so a column shape built for `a.Damage` records `a.Damage` in every module, `a` included (milestone
    /// 6 design 6.6 note (a)).
    public static String nameOutsideEveryModule(Type type) {
        return outsideEveryModule(type::displayName);
    }

    /// Returns what `work` returns, run outside every module, where each type of a module is named with its
    /// module, as [#nameOutsideEveryModule(Type)] names one.
    public static <T> T outsideEveryModule(Supplier<T> work) {
        return ScopedValue.where(NAME, NO_MODULE).call(work::get);
    }

    /// Returns whether `function` belongs to another module than the one compiling on this thread: a function
    /// or a lambda that an import reaches (milestone 6 design 6.6), whose body is that module's, never this one's.
    public static boolean isForeign(ValueFunction function) {
        var module = switch (function) {
            case FunctionSymbol named -> named.module();
            case LambdaSymbol lambda -> lambda.module();
        };
        return module != null && isOtherThan(module);
    }

    /// Returns whether a module compiles on this thread and it is not `moduleName`.
    static boolean isOtherThan(String moduleName) {
        return NAME.isBound() && !NAME.get().equals(moduleName);
    }
}
