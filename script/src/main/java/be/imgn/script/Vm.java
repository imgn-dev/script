package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.runtime.VmRuntime;

/// A VM: the long-lived state scripts run against. A VM is confined to one thread at a time and is not thread-safe.
///
/// @since 0.1.0
public final class Vm {

    private final VmRuntime runtime;

    Vm(PrintSink printSink) {
        this.runtime = new VmRuntime(printSink);
    }

    /// Compiles `source` as a module, installs it, and runs its top-level statements.
    ///
    /// The module is named after the source (see [Source]). Installation is all or nothing: if compilation
    /// fails or the top-level statements trap, the module is not installed, and a module of the same name can
    /// be loaded later.
    ///
    /// @param source the module's source
    /// @throws NullPointerException if `source` is `null`
    /// @throws IllegalArgumentException if the module name derived from the source name is not an identifier,
    ///     or is a keyword
    /// @throws IllegalStateException if a module of that name is already loaded in this VM
    /// @throws CompilationException if the source has compile errors; it carries every diagnostic
    /// @throws ScriptTrap if the module's top-level statements trap
    /// @since 0.1.0
    public void load(Source source) {
        requireNonNull(source, "source");
        var moduleName = ModuleNames.fromSourceName(source.name());
        if (!ModuleNames.isValid(moduleName)) {
            throw new IllegalArgumentException("'" + moduleName + "' (from source '" + source.name()
                    + "') is not a valid module name: it must be an identifier and not a keyword");
        }
        if (runtime.isInstalled(moduleName)) {
            throw new IllegalStateException("a module named '" + moduleName + "' is already loaded");
        }
        var compiled = Compiler.compile(source, moduleName);
        if (compiled.hasErrors()) {
            throw new CompilationException(source.name(), compiled.diagnostics());
        }
        runtime.install(compiled);
    }
}
