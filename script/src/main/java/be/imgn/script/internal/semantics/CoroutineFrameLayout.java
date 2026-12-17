package be.imgn.script.internal.semantics;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// The frame of a coroutine function (milestone 10 design 4.2), as lowering lays it out: its frame variables, the
/// parameters first, then the variables live at a `wait`, each in the order it is first met; its states, one per
/// `wait` in source order; the layout of the variables' scalars in the frame's `int`, `float`, `long` and reference
/// arrays, which the VM builds the resume slot's `CaptureLayout` from; and its body fingerprint (design 6.2).
///
/// @param variables the frame variables
/// @param states the states 1 to n, in order: state `k` is `states.get(k - 1)`
/// @param shape the frame's layout: the variables' scalars in each array, in the order of `variables`
/// @param fingerprint the first 64 bits of the SHA-256 of the function's canonical text (design 6.2)
public record CoroutineFrameLayout(
        List<FrameVariable> variables, List<FrameState> states, CaptureShape shape, long fingerprint) {

    public CoroutineFrameLayout {
        variables = List.copyOf(variables);
        states = List.copyOf(states);
    }

    /// Returns this layout with the fingerprint `newFingerprint`.
    public CoroutineFrameLayout withFingerprint(long newFingerprint) {
        return new CoroutineFrameLayout(variables, states, shape, newFingerprint);
    }

    /// A frame variable (design 4.2): a logical variable of the coroutine, named or hidden, whose scalars a
    /// suspension spills into the frame and a resume reloads.
    ///
    /// @param name its name in the frame: a named variable's own, a hidden one's `$end#2`, after its role and the
    ///     ordinal of its loop
    /// @param variable the variable, of its script type, before scalarisation
    /// @param scalars the locals of its scalars, in layout order: itself for a variable of a scalar type
    /// @param role what it is to its loop (design 6.1)
    /// @param held the held collection of the loop whose counter it is, for an index or an entry index role;
    ///     `null` otherwise
    public record FrameVariable(
            String name,
            LocalVariable variable,
            List<LocalVariable> scalars,
            FrameRole role,
            @Nullable LocalVariable held) {

        public FrameVariable {
            scalars = List.copyOf(scalars);
        }
    }

    /// What a frame variable is to the loop that declares it (design 6.1): the reader of a save checks a loop's
    /// index against the length of its held collection.
    public enum FrameRole {
        /// Any variable but a suspending loop's counter.
        PLAIN,
        /// The index of a suspending loop over an array or a list.
        INDEX,
        /// The entry index of a suspending loop over a map, which counts removed entries too.
        ENTRY_INDEX
    }

    /// A state of the coroutine, its `wait` (design 6.1).
    ///
    /// @param form which wait it is
    /// @param callee the coroutine function a `wait f(args)` starts and joins; `null` for any other form
    /// @param liveSet the frame variables live there, in frame order
    /// @param line the source line of its `wait`, which inspection shows (design 8)
    /// @param until whether its `wait` is a `wait until c;`, which inspection describes as waiting until
    ///     a condition
    public record FrameState(
            BoundStatement.WaitForm form,
            @Nullable FunctionSymbol callee,
            List<FrameVariable> liveSet,
            int line,
            boolean until) {

        public FrameState {
            liveSet = List.copyOf(liveSet);
        }
    }
}
