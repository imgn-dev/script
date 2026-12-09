package be.imgn.script.internal.java;

/// The module that stands for the script class loaders in export checks (milestone 3 design 1.2): the unnamed
/// module of a class loader of its own, which has no parent and defines nothing.
///
/// A package is exported to it exactly when it is exported to every script class loader: unconditionally, or to
/// all unnamed modules (`--add-exports` or `--add-opens` to `ALL-UNNAMED`). So [#isExportedToScripts(Class)]
/// states exactly the access that generated code naming the class needs.
public final class ProbeModule {

    private ProbeModule() {}

    /// Returns whether the package of `type` is exported to script class loaders.
    public static boolean isExportedToScripts(Class<?> type) {
        return type.getModule().isExported(type.getPackageName(), Holder.PROBE);
    }

    /// Creates the probe on first use only.
    private static final class Holder {

        static final Module PROBE = new ProbeLoader().getUnnamedModule();
    }

    /// A class loader that defines no class: only its unnamed module is used.
    private static final class ProbeLoader extends ClassLoader {

        ProbeLoader() {
            super("imgn-script-export-probe", null);
        }
    }
}
