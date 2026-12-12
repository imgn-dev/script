package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.Type;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// What matching decided for the holders of a save (milestone 7 design 9.2, 9.3, X8), which the building of its
/// state follows: the current name and position of each saved module, the plan of each root, the current path of
/// each saved event, and each subscription's position in its registry list.
final class Decisions {

    /// Per saved module: its current name, `null` if it is dropped or missing.
    private final @Nullable String[] moduleNames;

    /// Per saved module: its position after the restore, from 1 in saved order; 0 if it is not kept.
    private final int[] positions;

    /// Per root: its plan, `null` if it is not kept.
    private final @Nullable ConversionPlan[] rootPlans;

    /// Per root: its current type, `null` if it is not kept.
    private final @Nullable Type[] rootTypes;

    /// Per root: the current name of its variable, or the current path of its host variable.
    private final @Nullable String[] rootNames;

    /// Per saved event: its current path, `null` if its subscriptions are cancelled.
    private final @Nullable String[] eventPaths;

    /// Per saved event: the current type of its handlers, `null` if its subscriptions are cancelled.
    private final @Nullable FunctionType[] handlerTypes;

    /// Per object: a subscription's position in its saved registry list, -1 for any other object.
    private final int[] sequences;

    Decisions(SaveSkeleton skeleton) {
        var modules = skeleton.modules().size();
        moduleNames = new String[modules];
        positions = new int[modules];
        var roots = skeleton.roots().size();
        rootPlans = new ConversionPlan[roots];
        rootTypes = new Type[roots];
        rootNames = new String[roots];
        var events = skeleton.schema().events().size();
        eventPaths = new String[events];
        handlerTypes = new FunctionType[events];
        sequences = new int[skeleton.objects().size()];
        Arrays.fill(sequences, -1);
        for (var list : skeleton.registryLists()) {
            var subscriptions = list.subscriptions();
            for (var position = 0; position < subscriptions.length; position++) {
                sequences[subscriptions[position]] = position;
            }
        }
    }

    @Nullable
    String[] moduleNames() {
        return moduleNames;
    }

    int[] positions() {
        return positions;
    }

    @Nullable
    ConversionPlan[] rootPlans() {
        return rootPlans;
    }

    @Nullable
    Type[] rootTypes() {
        return rootTypes;
    }

    @Nullable
    String[] rootNames() {
        return rootNames;
    }

    @Nullable
    String[] eventPaths() {
        return eventPaths;
    }

    @Nullable
    FunctionType[] handlerTypes() {
        return handlerTypes;
    }

    int[] sequences() {
        return sequences;
    }

    /// Returns whether the saved module `module` is kept.
    boolean keepsModule(int module) {
        return moduleNames[module] != null;
    }
}
