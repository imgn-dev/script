package be.imgn.script.internal.runtime;

import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.SwitchPoint;

/// What a snippet handle calls (milestone 2 design 6.4): a call site whose target is the installed snippet's method,
/// guarded by the VM's redefinition switch point. Used on the VM's thread only.
///
/// While the switch point is valid, a call goes straight to the method. After an incompatible redefinition, or a
/// reload that retires a publication, the next call takes the fallback, which relinks the slot: to the same
/// snippet with the new switch point if none of the definitions it linked against was retired, otherwise to a
/// current version of the snippet, found in a cache or compiled again. A compilation that fails throws from the
/// call and leaves the slot as it was, so that the next call tries again.
final class SnippetSlot {

    private static final MethodHandle RELINK_TARGET;

    static {
        try {
            RELINK_TARGET = MethodHandles.lookup()
                    .findVirtual(SnippetSlot.class, "relinkTarget", MethodType.methodType(MethodHandle.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private final VmSnippets snippets;
    private final SnippetKey key;
    private final MutableCallSite callSite;

    /// Calls [#relinkTarget()], then the target it returns.
    private final MethodHandle relink;

    private InstalledSnippet installed;

    /// The switch point of the redefinitions the slot was last linked under.
    private SwitchPoint linkedUnder;

    /// Creates the slot of a handle on the snippet `key`, targeting `installed`, a valid installation of it.
    SnippetSlot(VmSnippets snippets, SnippetKey key, InstalledSnippet installed) {
        this.snippets = snippets;
        this.key = key;
        var type = installed.method().type();
        this.callSite = new MutableCallSite(type);
        this.relink = MethodHandles.foldArguments(MethodHandles.exactInvoker(type), RELINK_TARGET.bindTo(this));
        this.installed = installed;
        link(installed);
    }

    /// Returns a handle that calls the slot's current target.
    MethodHandle invoker() {
        return callSite.dynamicInvoker();
    }

    /// Returns the snippet the slot targets; for tests.
    InstalledSnippet installed() {
        return installed;
    }

    /// Relinks the slot after the switch point it was linked with was invalidated, and returns its new target's
    /// method. Called by the fallback path of the slot's target; package-private rather than private only so
    /// that no tool sees it as unused, since it is called through a method handle.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet must be compiled again and no longer compiles
    MethodHandle relinkTarget() {
        var current = snippets.globals().areCurrent(installed.records()) ? installed : snippets.installed(key);
        link(current);
        return current.method();
    }

    /// Relinks the slot now if a redefinition invalidated the switch point it was linked under, as its next call
    /// would (design 5.20), so that the call does not compile.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet must be compiled again and no longer compiles
    void prepare() {
        if (linkedUnder.hasBeenInvalidated()) {
            var _ = relinkTarget();
        }
    }

    private void link(InstalledSnippet target) {
        installed = target;
        linkedUnder = snippets.globals().redefinitionSwitchPoint();
        callSite.setTarget(linkedUnder.guardWithTest(target.method(), relink));
    }
}
