package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The coroutines of a save rebuilt against the current code (milestone 10 design 6.4), as [CoroutineMatching]
/// decided: each made on its first reference, a value's or a join's, so that frames can refer to each other in any
/// order (5.13.3), from an array of `null`s as long as `COROUTINES`, which the bytes left bounded. A coroutine that
/// goes on or restarts is bound to the current function's resume slot; one that ended is a shell that only answers
/// how it ended. The values of the frames come as the decoder reads them; their suspensions are set last.
final class RestoredCoroutines {

    private final CoroutineMatching matching;
    private final SlotProvider provider;
    private final Layouts layouts;
    private final Decisions decisions;
    private final SaveSkeleton skeleton;
    private final @Nullable CoroutineHandle[] handles;

    /// The first slot of each frame variable's scalars in the frame's arrays of each kind, by current function.
    /// Looked up only.
    private final IdentityHashMap<ModuleStateSchema.Coroutine, int[][]> bases = new IdentityHashMap<>();

    RestoredCoroutines(
            CoroutineMatching matching,
            SlotProvider provider,
            Layouts layouts,
            Decisions decisions,
            SaveSkeleton skeleton) {
        this.matching = matching;
        this.provider = provider;
        this.layouts = layouts;
        this.decisions = decisions;
        this.skeleton = skeleton;
        this.handles = new CoroutineHandle[skeleton.coroutines().size()];
    }

    /// Returns the handle of the coroutine of the entry `entry`, made the first time.
    CoroutineHandle handle(int entry) {
        var handle = handles[entry];
        if (handle == null) {
            handle = make(entry);
            handles[entry] = handle;
        }
        return handle;
    }

    /// Returns the frame of the coroutine of the entry `entry`, one that goes on, restarts or holds a result.
    private CoroutineFrame frame(int entry) {
        return Objects.requireNonNull(handle(entry).frame(), "a coroutine with a frame");
    }

    private CoroutineHandle make(int entry) {
        return switch (matching.outcome(entry)) {
            case CoroutineMatching.FINISHED -> provider.endedCoroutine(true);
            case CoroutineMatching.CANCELLED -> provider.endedCoroutine(false);
            case CoroutineMatching.RESULT -> {
                var frame = bound(entry, ModuleIndex.NONE, true);
                frame.restoreFinished(true);
                yield frame.handle();
            }
            default -> {
                var position = matching.saved(entry).startingModule();
                var name = Objects.requireNonNull(decisions.moduleNames()[position], "a kept starting module");
                yield bound(entry, provider.moduleIndex(name), matching.owned(entry))
                        .handle();
            }
        };
    }

    /// Returns a coroutine of the current function of the entry `entry`, started by the module of index
    /// `startingModule`, which keeps its result if `keepsResult`.
    private CoroutineFrame bound(int entry, int startingModule, boolean keepsResult) {
        var current = matching.current(entry);
        var slot = provider.coroutineSlot(current.identity(), current.frameLayout());
        var type = current.type();
        if (!type.hasResult()) {
            return provider.restoredCoroutine(slot, startingModule, 0, 0, 0, 0, keepsResult);
        }
        var layout = layouts.layoutOf(type.resultType());
        return provider.restoredCoroutine(
                slot,
                startingModule,
                layout.kindCount(ScalarKind.INT),
                layout.kindCount(ScalarKind.FLOAT),
                layout.kindCount(ScalarKind.LONG),
                layout.kindCount(ScalarKind.REFERENCE),
                keepsResult);
    }

    /// Stores `scalars`, the value of the frame variable `position` of the entry `entry` in its current type's
    /// layout order, into the coroutine's frame slots.
    void storeVariable(int entry, int position, @Nullable Object[] scalars) {
        var current = matching.current(entry);
        var frame = frame(entry);
        var next = basesOf(current)[position].clone();
        var layout = layouts.layoutOf(current.variables().get(position).type());
        var index = 0;
        for (var scalar : layout.scalars()) {
            var slot = next[scalar.kind().position()]++;
            var value = scalars[index];
            index++;
            switch (scalar.kind()) {
                case INT -> frame.storeInt(slot, intOf(value));
                case FLOAT -> frame.storeFloat(slot, (Float) Objects.requireNonNull(value));
                case LONG -> frame.storeLong(slot, (Long) Objects.requireNonNull(value));
                default -> frame.storeReference(slot, value);
            }
        }
    }

    /// Stores `scalars`, the result of the entry `entry` in its current result type's layout order.
    void storeResult(int entry, @Nullable Object[] scalars) {
        var frame = frame(entry);
        var layout = layouts.layoutOf(matching.current(entry).type().resultType());
        var next = new int[ScalarKind.values().length];
        var index = 0;
        for (var scalar : layout.scalars()) {
            var slot = next[scalar.kind().position()]++;
            var value = scalars[index];
            index++;
            switch (scalar.kind()) {
                case INT -> frame.storeResultInt(slot, intOf(value));
                case FLOAT -> frame.storeResultFloat(slot, (Float) Objects.requireNonNull(value));
                case LONG -> frame.storeResultLong(slot, (Long) Objects.requireNonNull(value));
                default -> frame.storeResultReference(slot, value);
            }
        }
    }

    private static int intOf(@Nullable Object value) {
        return value instanceof Boolean bool ? (bool ? 1 : 0) : (Integer) Objects.requireNonNull(value);
    }

    /// Returns the first slot of each frame variable's scalars of `current`, by kind: variable order, each kind in
    /// its own array, as lowering lays frames out.
    private int[][] basesOf(ModuleStateSchema.Coroutine current) {
        return bases.computeIfAbsent(current, _ -> {
            var variables = current.variables();
            var result = new int[variables.size()][];
            var next = new int[ScalarKind.values().length];
            for (var position = 0; position < variables.size(); position++) {
                result[position] = next.clone();
                for (var scalar :
                        layouts.layoutOf(variables.get(position).type()).scalars()) {
                    next[scalar.kind().position()]++;
                }
            }
            return result;
        });
    }

    /// Sets the suspension of every coroutine that goes on or restarts, and returns what the restore attaches: the
    /// clock, the tick and those coroutines, in entry order, which is their start order.
    DetachedState.Coroutines finish() {
        var live = new ArrayList<CoroutineFrame>();
        for (var entry = 0; entry < handles.length; entry++) {
            var outcome = matching.outcome(entry);
            if (outcome != CoroutineMatching.SUSPENDED && outcome != CoroutineMatching.RESET) {
                continue;
            }
            var frame = frame(entry);
            var saved = matching.saved(entry);
            if (outcome == CoroutineMatching.RESET) {
                frame.restoreSuspension(0, CoroutineFrame.WAIT_NEXT, 0, 0, skeleton.tick(), null, false);
            } else {
                var joined = matching.joined(entry);
                var kind = switch (saved.waitKind()) {
                    case SaveFormat.WAIT_SECONDS -> CoroutineFrame.WAIT_DEADLINE;
                    case SaveFormat.WAIT_TICK -> CoroutineFrame.WAIT_TICK;
                    case SaveFormat.WAIT_JOIN -> CoroutineFrame.WAIT_JOIN;
                    default -> CoroutineFrame.WAIT_NEXT;
                };
                frame.restoreSuspension(
                        saved.state(),
                        kind,
                        saved.deadline(),
                        saved.tickDeadline(),
                        saved.suspendedTick(),
                        joined < 0 ? null : handle(joined),
                        matching.owns(entry));
            }
            live.add(frame);
        }
        return new DetachedState.Coroutines(skeleton.clock(), skeleton.tick(), live);
    }
}
