package be.imgn.script.internal.semantics;

import be.imgn.script.internal.vm.ModuleInterface;
import org.jspecify.annotations.Nullable;

/// A module that `import m;` or `import m as n;` binds (milestone 6 design 6.2): its exports are reached as
/// its members, `m.f(...)`, `m.T`, `m.x`, and it is not a value (E0231).
public final class ModuleSymbol implements Symbol {

    private final String name;
    private final String moduleName;
    private final @Nullable ModuleInterface moduleInterface;

    /// Creates the symbol of the module `moduleName` bound under `name`, whose installed interface is
    /// `moduleInterface`; `null` after an import that was reported (E0301, E0304), so that its uses report
    /// nothing more.
    ModuleSymbol(String name, String moduleName, @Nullable ModuleInterface moduleInterface) {
        this.name = name;
        this.moduleName = moduleName;
        this.moduleInterface = moduleInterface;
    }

    /// Returns the name the import binds: the module's own, or the alias after `as`.
    @Override
    public String name() {
        return name;
    }

    /// Returns the module's own name.
    public String moduleName() {
        return moduleName;
    }

    /// Returns the interface of the installation imported, or `null` for an import that was reported.
    public @Nullable ModuleInterface moduleInterface() {
        return moduleInterface;
    }

    @Override
    public String toString() {
        return "import " + moduleName + (name.equals(moduleName) ? "" : " as " + name);
    }
}
