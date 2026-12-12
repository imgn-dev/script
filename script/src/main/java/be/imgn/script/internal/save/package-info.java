/// Saving a VM's state (milestone 7): the binary format, its writer, and what the writer reads of a VM. The
/// writer walks a read-only view of the VM, [VmStateView], which the runtime implements, so that nothing of the
/// runtime's package-private state becomes public.
@NullMarked
package be.imgn.script.internal.save;

import org.jspecify.annotations.NullMarked;
