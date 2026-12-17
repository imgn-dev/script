package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SavedCoroutine;
import be.imgn.script.internal.save.SavedCoroutineEntry;
import be.imgn.script.internal.save.SavedFunctionEntry;
import be.imgn.script.internal.save.SavedType;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Matches a save's coroutines to the current code (milestone 10 design 6.3, 6.4): proves the description of each
/// coroutine function saved coroutines use equal to the current function's, or asks a [Mismatch.CoroutineChanged]
/// once per function; then, every answer known, applies them all at once and runs the cascades once, in entry
/// order: a cancelled coroutine cancels its owned child and its waiters, a reset one restarts and abandons its join,
/// cancelling its owned child. The coroutines a dropped module started are cancelled with no question. What is
/// decided is each entry's **outcome**, and from it which roots of the skeleton, the entries' values, are kept.
final class CoroutineMatching {

    /// A coroutine that finished: a handle to it, or the owned child of a unit callee.
    static final int FINISHED = 0;

    /// A suspended coroutine that goes on as saved.
    static final int SUSPENDED = 1;

    /// An owned child that finished, its result kept for its owner.
    static final int RESULT = 2;

    /// A coroutine that ended otherwise: cancelled, or trapped, as saved or by the cascades.
    static final int CANCELLED = 3;

    /// A suspended coroutine that restarts: at state 0, with its saved parameters, on the next tick.
    static final int RESET = 4;

    private static final String EDITED = "was edited";
    private static final Set<Answer.Kind> CANCEL = Set.of(Answer.Kind.CANCEL);
    private static final Set<Answer.Kind> CANCEL_OR_RESET = Set.of(Answer.Kind.CANCEL, Answer.Kind.RESET);

    private final SaveSkeleton skeleton;
    private final CurrentCode code;
    private final Map<String, String> moduleRenames;
    private final TypeMatcher types;
    private final MigrationLog log;
    private final Decisions decisions;

    /// Per entry: its outcome; the entry it joins once resets dropped their joins, -1 for none; whether it owns
    /// that entry; whether a coroutine that goes on owns it.
    private final int[] outcomes;

    private final int[] joins;
    private final boolean[] owns;
    private final boolean[] owned;

    /// Per function entry: the current function its coroutines go on or restart in, `null` if none does.
    private final ModuleStateSchema.@Nullable Coroutine[] currents;

    CoroutineMatching(
            SaveSkeleton skeleton,
            CurrentCode code,
            Map<String, String> moduleRenames,
            TypeMatcher types,
            MigrationLog log,
            Decisions decisions) {
        this.skeleton = skeleton;
        this.code = code;
        this.moduleRenames = moduleRenames;
        this.types = types;
        this.log = log;
        this.decisions = decisions;
        var count = skeleton.coroutines().size();
        outcomes = new int[count];
        joins = new int[count];
        owns = new boolean[count];
        owned = new boolean[count];
        currents = new ModuleStateSchema.Coroutine[skeleton.schema().functions().size()];
    }

    /// Decides every entry's outcome: asks the questions, in entry order of the first coroutine of each function,
    /// then applies the answers and runs the cascades.
    ///
    /// @throws be.imgn.script.InvalidSaveException if a function's fingerprint equals the current one's while its
    ///     description does not
    void match() {
        var count = outcomes.length;
        var cancelled = new boolean[count];
        readOutcomes(cancelled);
        applyAnswers(cancelled);
        for (var entry = 0; entry < count; entry++) {
            if (outcomes[entry] == RESET) {
                releaseChild(entry, cancelled);
                joins[entry] = -1;
            }
        }
        cascade(cancelled);
        for (var entry = 0; entry < count; entry++) {
            if (outcomes[entry] == SUSPENDED && joins[entry] >= 0 && owns[entry]) {
                owned[joins[entry]] = true;
            }
        }
    }

    /// Sets each entry's outcome as saved, its join and ownership; cancels, in `cancelled` too, the suspended
    /// coroutines a dropped module started.
    private void readOutcomes(boolean[] cancelled) {
        var entries = skeleton.coroutines();
        for (var entry = 0; entry < outcomes.length; entry++) {
            var saved = entries.get(entry);
            joins[entry] = saved.joined();
            owns[entry] = saved.owned();
            outcomes[entry] = switch (saved.status()) {
                case SaveFormat.COROUTINE_FINISHED -> FINISHED;
                case SaveFormat.COROUTINE_SUSPENDED -> SUSPENDED;
                case SaveFormat.COROUTINE_RESULT -> RESULT;
                default -> CANCELLED;
            };
            if (outcomes[entry] == SUSPENDED && !decisions.keepsModule(saved.startingModule())) {
                outcomes[entry] = CANCELLED;
                cancelled[entry] = true;
            }
        }
    }

    /// Asks about the function of each coroutine that may go on, once per function, and applies its answer.
    private void applyAnswers(boolean[] cancelled) {
        var entries = skeleton.coroutines();
        var answers = new Answer.Kind[currents.length];
        for (var entry = 0; entry < outcomes.length; entry++) {
            if (outcomes[entry] != SUSPENDED && outcomes[entry] != RESULT) {
                continue;
            }
            var function = entries.get(entry).function();
            if (answers[function] == null) {
                answers[function] = matchFunction(function);
            }
            var answer = answers[function];
            if (answer == Answer.Kind.RESET && outcomes[entry] == SUSPENDED) {
                outcomes[entry] = RESET;
            } else if (answer != Answer.Kind.ACCEPT) {
                outcomes[entry] = CANCELLED;
                cancelled[entry] = true;
            }
        }
    }

    /// Ends the owned child the entry `entry` joins, if any: cancels a live one, releases a result. Returns the
    /// child it cancelled, or -1.
    private int releaseChild(int entry, boolean[] cancelled) {
        var child = joins[entry];
        if (child < 0 || !owns[entry]) {
            return -1;
        }
        switch (outcomes[child]) {
            case SUSPENDED, RESET -> {
                outcomes[child] = CANCELLED;
                cancelled[child] = true;
                return child;
            }
            case RESULT -> outcomes[child] = FINISHED;
            default -> {
                // Ended already.
            }
        }
        return -1;
    }

    /// Runs the cascades of the coroutines `cancelled` marks, which matching cancelled, in entry order, then of
    /// those they cancel: each releases its owned child and cancels the coroutines that go on waiting for it.
    private void cascade(boolean[] cancelled) {
        var count = outcomes.length;
        // The waiters of each entry, which go on as saved: those of entry e are waiters[starts[e]..starts[e+1]).
        var starts = new int[count + 1];
        var waiters = waitersOf(starts);
        var pending = new ArrayDeque<Integer>();
        for (var entry = 0; entry < count; entry++) {
            if (cancelled[entry]) {
                pending.add(entry);
            }
        }
        while (!pending.isEmpty()) {
            var entry = pending.poll();
            var child = releaseChild(entry, cancelled);
            if (child >= 0) {
                pending.add(child);
            }
            for (var index = starts[entry]; index < starts[entry + 1]; index++) {
                var waiter = waiters[index];
                if (outcomes[waiter] == SUSPENDED) {
                    outcomes[waiter] = CANCELLED;
                    cancelled[waiter] = true;
                    pending.add(waiter);
                }
            }
        }
    }

    /// Returns the coroutines that go on waiting for each entry, in entry order, those of entry `e` at the positions
    /// `starts[e]` to `starts[e + 1] - 1`, which it fills.
    private int[] waitersOf(int[] starts) {
        var count = outcomes.length;
        for (var entry = 0; entry < count; entry++) {
            if (outcomes[entry] == SUSPENDED && joins[entry] >= 0) {
                starts[joins[entry] + 1]++;
            }
        }
        for (var entry = 0; entry < count; entry++) {
            starts[entry + 1] += starts[entry];
        }
        var waiters = new int[starts[count]];
        var cursors = starts.clone();
        for (var entry = 0; entry < count; entry++) {
            if (outcomes[entry] == SUSPENDED && joins[entry] >= 0) {
                waiters[cursors[joins[entry]]++] = entry;
            }
        }
        return waiters;
    }

    /// Returns what becomes of the coroutines of the saved function `function`: [Answer.Kind#ACCEPT] if its
    /// description equals the current function's, else the answer to its [Mismatch.CoroutineChanged]
    /// ([Answer.Kind#CANCEL] or [Answer.Kind#RESET]; [Answer.Kind#FAIL] counts as `cancel`, the restore failing).
    private Answer.Kind matchFunction(int function) {
        var saved = skeleton.schema().functions().get(function);
        var savedCoroutine = savedCoroutineOf(saved);
        var savedType = (SavedType.Function) skeleton.schema().type(saved.type());
        // A module the save does not list, one a save of chosen modules left out, is the current module of its name.
        var currentModule = moduleRenames.getOrDefault(saved.module(), saved.module());
        var current = code.coroutine(FunctionIdentity.coroutine(currentModule, saved.name()));
        var reason = reasonOf(savedType, savedCoroutine, current);
        if (reason == null) {
            var found = Objects.requireNonNull(current);
            var same = sameDescription(savedCoroutine, found);
            if (saved.fingerprint() == found.fingerprint()) {
                if (!same) {
                    throw ApiAccess.factory()
                            .newInvalidSaveException(
                                    savedCoroutine.offset(),
                                    "invalid save at byte " + savedCoroutine.offset() + ": the coroutine function "
                                            + saved.module() + "." + saved.name()
                                            + " has the current fingerprint but another frame");
                }
                currents[function] = found;
                return Answer.Kind.ACCEPT;
            }
            reason = EDITED;
        }
        var mismatch = new Mismatch.CoroutineChanged(saved.module() + "." + saved.name(), reason);
        var answer = log.ask(mismatch, reason.equals(EDITED) ? CANCEL_OR_RESET : CANCEL);
        if (answer.kind() == Answer.Kind.RESET) {
            currents[function] = current;
            return Answer.Kind.RESET;
        }
        return Answer.Kind.CANCEL;
    }

    /// Returns why the coroutines of a saved function of type `savedType` and frame `savedCoroutine` cannot go on
    /// in `current`, its current form, other than an edit of its body, or `null`.
    private @Nullable String reasonOf(
            SavedType.Function savedType,
            SavedCoroutine savedCoroutine,
            ModuleStateSchema.@Nullable Coroutine current) {
        if (current == null) {
            return "is not in the current code";
        }
        if (!sameParameterTypes(savedType, current)) {
            return "has other parameter types";
        }
        if (!sameParameterNames(savedType, savedCoroutine, current)) {
            return "has other parameter names";
        }
        var savedResult = savedType.result();
        var hasResult = current.type().hasResult();
        var sameResult = (savedResult != SavedType.Function.NO_RESULT) == hasResult
                && (!hasResult || types.isSame(savedResult, current.type().resultType()));
        return sameResult ? null : "has another result type";
    }

    private boolean sameParameterTypes(SavedType.Function savedType, ModuleStateSchema.Coroutine current) {
        var parameters = savedType.parameters();
        var currentParameters = current.type().parameterTypes();
        var same = parameters.size() == currentParameters.size();
        for (var index = 0; same && index < parameters.size(); index++) {
            same = types.isSame(parameters.get(index), currentParameters.get(index));
        }
        return same;
    }

    private static boolean sameParameterNames(
            SavedType.Function savedType, SavedCoroutine savedCoroutine, ModuleStateSchema.Coroutine current) {
        var same = true;
        for (var index = 0; same && index < savedType.parameters().size(); index++) {
            same = savedCoroutine
                    .variables()
                    .get(index)
                    .name()
                    .equals(current.variables().get(index).name());
        }
        return same;
    }

    /// Returns whether the saved frame `saved` describes the current frame `current` entry by entry: the same frame
    /// variables (names, types, roles, held variables) and the same states (forms, callees, live sets).
    private boolean sameDescription(SavedCoroutine saved, ModuleStateSchema.Coroutine current) {
        return sameVariables(saved.variables(), current.variables()) && sameStates(saved.states(), current.states());
    }

    private boolean sameVariables(
            List<SavedCoroutine.Variable> variables, List<ModuleStateSchema.FrameVariable> currentVariables) {
        var same = variables.size() == currentVariables.size();
        for (var index = 0; same && index < variables.size(); index++) {
            var variable = variables.get(index);
            var currentVariable = currentVariables.get(index);
            same = variable.name().equals(currentVariable.name())
                    && variable.role() == roleOf(currentVariable.role())
                    && variable.held() == currentVariable.held()
                    && types.isSame(variable.type(), currentVariable.type());
        }
        return same;
    }

    private boolean sameStates(List<SavedCoroutine.State> states, List<ModuleStateSchema.FrameState> currentStates) {
        var same = states.size() == currentStates.size();
        for (var index = 0; same && index < states.size(); index++) {
            var state = states.get(index);
            var currentState = currentStates.get(index);
            same = state.form() == formOf(currentState.form())
                    && state.liveSet().equals(currentState.liveSet())
                    && sameCallee(state.callee(), currentState.callee());
        }
        return same;
    }

    private boolean sameCallee(int saved, @Nullable FunctionIdentity current) {
        if (saved < 0 || current == null) {
            return saved < 0 && current == null;
        }
        var callee = skeleton.schema().functions().get(saved);
        var module = moduleRenames.getOrDefault(callee.module(), callee.module());
        return current.equals(FunctionIdentity.coroutine(module, callee.name()));
    }

    private static int roleOf(CoroutineFrameLayout.FrameRole role) {
        return switch (role) {
            case PLAIN -> SaveFormat.ROLE_PLAIN;
            case INDEX -> SaveFormat.ROLE_INDEX;
            case ENTRY_INDEX -> SaveFormat.ROLE_ENTRY_INDEX;
        };
    }

    private static int formOf(BoundStatement.WaitForm form) {
        return switch (form) {
            case NEXT -> SaveFormat.FORM_NEXT;
            case SECONDS -> SaveFormat.FORM_SECONDS;
            case HANDLE -> SaveFormat.FORM_HANDLE;
            case CALL -> SaveFormat.FORM_CALL;
            case TICKS -> SaveFormat.FORM_TICKS;
        };
    }

    private static SavedCoroutine savedCoroutineOf(SavedFunctionEntry saved) {
        var coroutine = saved.coroutine();
        if (coroutine == null) {
            throw new IllegalStateException("a coroutine entry names a function without a frame");
        }
        return coroutine;
    }

    /// Returns the outcome of the entry `entry`.
    int outcome(int entry) {
        return outcomes[entry];
    }

    /// Returns the entry the entry `entry`, which goes on, joins, or -1.
    int joined(int entry) {
        return joins[entry];
    }

    /// Returns whether the entry `entry`, which goes on, owns the entry it joins.
    boolean owns(int entry) {
        return owns[entry];
    }

    /// Returns whether a coroutine that goes on owns the entry `entry`.
    boolean owned(int entry) {
        return owned[entry];
    }

    /// Returns the current function the coroutines of the entry `entry` go on or restart in.
    ModuleStateSchema.Coroutine current(int entry) {
        var function = skeleton.coroutines().get(entry).function();
        var current = currents[function];
        if (current == null) {
            throw new IllegalStateException("no current function for coroutine " + entry);
        }
        return current;
    }

    /// Returns the saved entry `entry`.
    SavedCoroutineEntry saved(int entry) {
        return skeleton.coroutines().get(entry);
    }

    /// Marks the kept roots of the coroutines' values in `decisions` (their names, which keep them, and current
    /// types) and their saved types in `rootSavedTypes`: every live frame variable of a coroutine that goes on,
    /// the parameters of one that restarts, and the result of an owned child that keeps it.
    void markRoots(int[] rootSavedTypes) {
        var roots = skeleton.roots();
        for (var root = 0; root < roots.size(); root++) {
            var savedRoot = roots.get(root);
            var kind = savedRoot.kind();
            if (kind != SaveSkeleton.Root.COROUTINE_VARIABLE && kind != SaveSkeleton.Root.COROUTINE_RESULT) {
                continue;
            }
            var entry = savedRoot.owner();
            var outcome = outcomes[entry];
            var function = skeleton.schema().functions().get(saved(entry).function());
            if (kind == SaveSkeleton.Root.COROUTINE_RESULT) {
                if (outcome == RESULT) {
                    var current = current(entry);
                    decisions.rootNames()[root] = "result";
                    decisions.rootTypes()[root] = current.type().resultType();
                    rootSavedTypes[root] =
                            ((SavedType.Function) skeleton.schema().type(function.type())).result();
                }
                continue;
            }
            var position = savedRoot.position();
            var kept = outcome == SUSPENDED
                    || (outcome == RESET
                            && position < current(entry).type().parameterTypes().size());
            if (kept) {
                var variable = current(entry).variables().get(position);
                decisions.rootNames()[root] = variable.name();
                decisions.rootTypes()[root] = variable.type();
                rootSavedTypes[root] =
                        savedCoroutineOf(function).variables().get(position).type();
            }
        }
    }
}
