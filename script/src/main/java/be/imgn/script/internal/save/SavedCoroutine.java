package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;

/// The frame of a coroutine function as a save describes it (milestone 10 design 6.1, 6.3): its frame variables,
/// with their roles and held variables, and its states, with their forms, callees and live sets. The reader checks
/// that it is well formed by rules that need no code; a restore uses it only once it is proved equal to the
/// current function's.
///
/// @param variables the frame variables, the parameters first
/// @param states the states 1 to n, in order: state `k` is `states.get(k - 1)`
/// @param offset where its function entry starts in the file, which a matcher names when it finds it malformed
public record SavedCoroutine(List<Variable> variables, List<State> states, int offset) {

    public SavedCoroutine {
        variables = List.copyOf(variables);
        states = List.copyOf(states);
    }

    /// Returns the live set of the state `state`, from 0: the parameters, the first `parameterCount` frame
    /// variables, for state 0.
    public List<Integer> liveSet(int state, int parameterCount) {
        if (state > 0) {
            return states.get(state - 1).liveSet();
        }
        var parameters = new ArrayList<Integer>(parameterCount);
        for (var position = 0; position < parameterCount; position++) {
            parameters.add(position);
        }
        return parameters;
    }

    /// Returns the form of the state `state`, from 0: [SaveFormat#FORM_NEXT] for state 0.
    public int form(int state) {
        return state == 0 ? SaveFormat.FORM_NEXT : states.get(state - 1).form();
    }

    /// A frame variable.
    ///
    /// @param name its name
    /// @param type the index of its type
    /// @param role [SaveFormat#ROLE_PLAIN], [SaveFormat#ROLE_INDEX] or [SaveFormat#ROLE_ENTRY_INDEX]
    /// @param held the position of a loop counter's held variable; -1 for a plain variable
    public record Variable(String name, int type, int role, int held) {}

    /// A state.
    ///
    /// @param form [SaveFormat#FORM_NEXT], [SaveFormat#FORM_SECONDS], [SaveFormat#FORM_HANDLE],
    ///     [SaveFormat#FORM_CALL] or [SaveFormat#FORM_TICKS]
    /// @param callee the function entry of a `wait f(args)`'s callee, a coroutine function; -1 for another form
    /// @param liveSet the positions of the frame variables live there, increasing
    public record State(int form, int callee, List<Integer> liveSet) {

        public State {
            liveSet = List.copyOf(liveSet);
        }
    }
}
