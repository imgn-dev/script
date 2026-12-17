package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.Subscription;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The modules whose state a save holds (design 5.13.3): every installed module, or those the host chose. A module
/// left out keeps none of its state: its variables, the subscriptions it owns, the coroutines it started. What the
/// saved state refers to of it is code, saved as such: a function value of it is its function's identity. A
/// subscription it owns, or a live coroutine it started, held by the saved state cannot be saved without the
/// module, so the save is refused, naming where the saved state holds it.
final class SaveScope {

    /// The scope of a save of every module.
    static final SaveScope ALL = new SaveScope(null, List.of());

    /// The names of the modules saved; `null` for all. Looked up only, never iterated.
    private final @Nullable Set<String> saved;

    /// The name of each installed module, by module index. Looked up only, never iterated.
    private final Map<Integer, String> namesByIndex = new HashMap<>();

    private SaveScope(@Nullable Set<String> saved, List<VmStateView.ModuleState> modules) {
        this.saved = saved;
        for (var module : modules) {
            namesByIndex.put(module.index(), module.name());
        }
    }

    /// Returns the scope of a save of the modules named `saved`, installed modules of `view`.
    static SaveScope of(Set<String> saved, VmStateView view) {
        return new SaveScope(Set.copyOf(saved), view.modules());
    }

    /// Returns whether the save holds the state of the module `name`.
    boolean saves(String name) {
        return saved == null || saved.contains(name);
    }

    /// Returns whether the save holds `subscription`, an entry of a registry list: whether it holds its owner's
    /// state.
    boolean saves(Subscription subscription) {
        return saves(subscription.owner());
    }

    /// Returns whether the save holds `coroutine`, a live coroutine: whether it holds its starting module's state.
    boolean savesLive(CoroutineHandle coroutine) {
        return excludedStarter(coroutine) == null;
    }

    /// Checks that the save can hold `subscription`, which the saved state holds at `path`.
    ///
    /// @throws IllegalStateException if it is active and owned by a module the save leaves out
    void checkHeld(Subscription subscription, Supplier<String> path) {
        if (!subscription.isCancelled() && !saves(subscription)) {
            throw new IllegalStateException("cannot save: '" + path.get() + "' holds a subscription of module '"
                    + subscription.owner() + "', whose state the save leaves out");
        }
    }

    /// Checks that the save can hold `coroutine`, which the saved state holds at `path`.
    ///
    /// @throws IllegalStateException if it is live and was started by a module the save leaves out
    void checkHeld(CoroutineHandle coroutine, Supplier<String> path) {
        var starter = excludedStarter(coroutine);
        if (starter != null) {
            throw new IllegalStateException("cannot save: '" + path.get() + "' holds a coroutine started by module '"
                    + starter + "', whose state the save leaves out");
        }
    }

    /// Checks that the save can hold `coroutine`, which the saved coroutine `waiter` names waits for.
    ///
    /// @throws IllegalStateException if it is live and was started by a module the save leaves out
    void checkJoined(CoroutineHandle coroutine, String waiter) {
        var starter = excludedStarter(coroutine);
        if (starter != null) {
            throw new IllegalStateException("cannot save: " + waiter + " waits for a coroutine started by module '"
                    + starter + "', whose state the save leaves out");
        }
    }

    /// Returns the name of the module that started `coroutine` if it is live and the save leaves that module out;
    /// `null` otherwise.
    private @Nullable String excludedStarter(CoroutineHandle coroutine) {
        if (saved == null) {
            return null;
        }
        var frame = coroutine.frame();
        if (frame == null || !frame.isSuspended()) {
            return null;
        }
        var starter = namesByIndex.get(frame.startingModule());
        return starter == null || saved.contains(starter) ? null : starter;
    }
}
