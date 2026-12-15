package be.imgn.script.internal.vm;

import java.lang.invoke.MethodHandle;
import org.jspecify.annotations.Nullable;

/// What the installation of a module links into the global scope for its publications (milestone 6 design
/// 7.2, 7.3): the targets of their call sites and the cells of their variables, which the runtime holds.
public interface PublicationLinks {

    /// Returns the target of the call site of the published function `publication`: the dynamic invoker of the
    /// module's script call site of it, of the method's scalarised type, or, when `forHost`, for a host
    /// function the module replaces, its host bridge adapted as a host function is (design 7.3), of the host
    /// function's type, which takes records.
    MethodHandle functionTarget(Publication publication, boolean forHost);

    /// Returns the index of the publishing module in the VM (milestone 8 plan refinement 17), which the entries of
    /// its paths hold.
    int moduleIndex();

    /// Returns the cell of the published module variable `variable`, or `null` for a variable of a compound
    /// type, which has one cell per scalar and which the host cannot read.
    @Nullable
    Object variableCell(ModuleExport.VariableExport variable);
}
