package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.HostArrayBinding;
import be.imgn.script.internal.runtime.VmRuntime;
import java.util.List;

/// The host's handle on a host array of a [Vm]: an `Array<T>` global that scripts read and write in place, whose
/// elements live in the host's own primitive arrays, one per scalar of the element type ([#columns()]). An engine
/// declares it ([Engine.Builder#declareHostArray(String, ScriptType)]), and each VM of the engine binds its own
/// arrays to it ([Vm#hostArray(String)]).
///
/// ```java
/// HostArray particles = vm.hostArray("particles");
/// particles.bind(count, xs, ys, zs, vxs, vys, vzs, alive);   // the host's arrays, in column order
/// particles.setLength(count + 1);                            // after the host filled one more entry of each
/// ```
///
/// The arrays stay the host's: binding copies nothing, scripts read and write their entries in place, and the host
/// reads and writes them whenever it runs on the VM's thread, between calls or from a host function a script calls,
/// whose writes the script then sees. Scripts index the host array against the length the host set; they cannot
/// assign the host array itself, nor change its length. A script that stores it (`let snapshot = particles;`) makes
/// a copy of its first [#length()] elements, independent of the host's later writes.
///
/// Every method runs on the VM's thread, as every [Vm] method does. [#bind(int, Object...)] and [#setLength(int)]
/// may be called from a host function while a script runs, except while a script loop iterates the host array or a
/// call or loop has borrowed it: the loop's hoisted columns and length, and what the borrower sees, would change
/// under them, so both throw [IllegalStateException] then, which reaches the script as a `java exception` trap.
///
/// @since 0.1.0
public final class HostArray {

    private final HostArrayBinding binding;
    private final ScriptType elementType;
    private final VmRuntime runtime;

    HostArray(HostArrayBinding binding, ScriptType elementType, VmRuntime runtime) {
        this.binding = binding;
        this.elementType = elementType;
        this.runtime = runtime;
    }

    /// Returns the host array's path, such as `particles`.
    ///
    /// @return the path the engine declared it under
    /// @since 0.1.0
    public String name() {
        return binding.name();
    }

    /// Returns the type of the host array's elements, as the engine declared it.
    ///
    /// @return [ScriptType#I32], [ScriptType#I64], [ScriptType#F32], [ScriptType#BOOL], or the type of a record
    ///     declared or mapped as a struct
    /// @since 0.1.0
    public ScriptType elementType() {
        return elementType;
    }

    /// Returns the columns of the host array, in the order [#bind(int, Object...)] takes them: one per scalar of the
    /// element type, nested records flattened, in the order of their components.
    ///
    /// @return the columns, an immutable list
    /// @since 0.1.0
    public List<HostColumn> columns() {
        return binding.columns();
    }

    /// Returns the number of elements scripts see: the length the host set last, 0 until it binds arrays.
    ///
    /// @return the length
    /// @since 0.1.0
    public int length() {
        runtime.requireUsable();
        return binding.length();
    }

    /// Binds `columns`, the host's arrays, one per column in the order of [#columns()], and sets the length. The
    /// arrays replace those bound before; nothing is copied, and their contents need no check, since every value of
    /// an `int`, `long`, `float` or `boolean` entry is a valid script value.
    ///
    /// @param length the number of elements scripts see: at most the length of each array
    /// @param columns the arrays, each of exactly its column's class
    /// @throws NullPointerException if `columns` is `null`
    /// @throws IllegalArgumentException naming the column if the number of arrays differs from the number of
    ///     columns, an array is `null` or not of exactly its column's class, the same array is given twice or is
    ///     bound to another host array of this VM, or `length` is negative or larger than an array's length
    /// @throws IllegalStateException if a script loop iterates the host array or a script has borrowed it
    /// @since 0.1.0
    public void bind(int length, Object... columns) {
        runtime.requireDefinitionsUnlocked();
        requireNonNull(columns, "columns");
        binding.bind(length, columns.clone());
    }

    /// Sets the number of elements scripts see, keeping the bound arrays: after the host filled entries beyond the
    /// length, or to drop the last ones.
    ///
    /// @param length the number of elements: at most the length of each bound array
    /// @throws IllegalArgumentException if `length` is negative or larger than the length of a bound array
    /// @throws IllegalStateException if a script loop iterates the host array or a script has borrowed it
    /// @since 0.1.0
    public void setLength(int length) {
        runtime.requireDefinitionsUnlocked();
        binding.setLength(length);
    }
}
