package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;

/// Reads the frame of a coroutine function entry of a save's schema (milestone 10 design 6.1) and checks that it is
/// well formed against the function type it names, by rules that need no code (6.3): the frame variables have
/// distinct names; the first `p` of them are the parameters, with the type's parameter types and the plain role,
/// and are in every live set; a role is 0 to 2; a loop counter (role 1 or 2) is an `i32` whose held variable is
/// another, plain, variable, of a list or an array type for role 1, of a map type for role 2, and in every live set
/// that holds the counter; a form is 0 to 3, or 4 from version 3; a live set is increasing and names frame
/// variables. A callee's entry, which may come later, is checked once the table is read ([SchemaReader]). The work is
/// linear in the bytes read.
final class CoroutineEntryReader {

    /// The fewest bytes of a frame variable: its name, its type and its role.
    private static final int VARIABLE_BYTES = 3;

    /// The fewest bytes of a state: its form and its live set's count.
    private static final int STATE_BYTES = 2;

    private final SaveInput input;
    private final List<SavedType> types;

    /// The last state form the save's version knows.
    private final int lastForm;

    /// Creates the reader of the coroutine function entries of a save of format `version`.
    CoroutineEntryReader(SaveInput input, List<SavedType> types, int version) {
        this.input = input;
        this.types = types;
        this.lastForm = version >= SaveFormat.VERSION ? SaveFormat.FORM_TICKS : SaveFormat.FORM_CALL;
    }

    /// Reads the frame of the entry that starts at `offset`, whose function type is `type`.
    SavedCoroutine read(int offset, SavedType.Function type) {
        var variables = readVariables(offset, type);
        var states = readStates(variables, type.parameters().size());
        return new SavedCoroutine(variables, states, offset);
    }

    private List<SavedCoroutine.Variable> readVariables(int offset, SavedType.Function type) {
        var count = input.readCount(VARIABLE_BYTES, "frame variables");
        var parameters = type.parameters();
        if (count < parameters.size()) {
            throw input.failure(
                    offset, count + " frame variables, fewer than the " + parameters.size() + " parameters");
        }
        var variables = new ArrayList<SavedCoroutine.Variable>(count);
        var offsets = new int[count];
        for (var position = 0; position < count; position++) {
            offsets[position] = input.position();
            var name = input.readString("a frame variable name");
            var variableType = input.readIndex(types.size(), "type");
            var roleOffset = input.position();
            var role = input.readByte();
            var held = -1;
            switch (role) {
                case SaveFormat.ROLE_PLAIN -> {
                    // No held variable.
                }
                case SaveFormat.ROLE_INDEX, SaveFormat.ROLE_ENTRY_INDEX ->
                    held = input.readIndex(count, "frame variable");
                default -> throw input.failure(roleOffset, "unknown frame variable role " + role);
            }
            if (position < parameters.size() && (variableType != parameters.get(position) || role != 0)) {
                throw input.failure(
                        offsets[position],
                        "the frame variable " + position + " is not the parameter of the function type");
            }
            variables.add(new SavedCoroutine.Variable(name, variableType, role, held));
        }
        var repeated = IndexSort.firstRepeatedName(variables, SavedCoroutine.Variable::name);
        if (repeated >= 0) {
            throw input.failure(
                    offsets[repeated],
                    "the frame variable "
                            + BoundedText.quoted(variables.get(repeated).name()) + " appears twice");
        }
        for (var position = 0; position < count; position++) {
            checkCounter(variables, position, offsets[position]);
        }
        return variables;
    }

    /// Checks the frame variable `position` of `variables` if it is a loop counter: an `i32`, whose held variable
    /// is another, plain variable, of a list or array type for an index, of a map type for an entry index.
    private void checkCounter(List<SavedCoroutine.Variable> variables, int position, int offset) {
        var variable = variables.get(position);
        if (variable.role() == SaveFormat.ROLE_PLAIN) {
            return;
        }
        if (!(types.get(variable.type()) instanceof SavedType.Simple(var kind)) || kind != SaveFormat.TYPE_I32) {
            throw input.failure(offset, "the loop counter " + position + " is not an i32");
        }
        var held = variables.get(variable.held());
        var heldType = types.get(held.type());
        var fits = variable.role() == SaveFormat.ROLE_INDEX
                ? heldType instanceof SavedType.Sequence
                : heldType instanceof SavedType.MapOf;
        if (variable.held() == position || held.role() != SaveFormat.ROLE_PLAIN || !fits) {
            throw input.failure(
                    offset,
                    "the loop counter " + position + " holds the frame variable " + variable.held()
                            + ", which is no collection its loop can hold");
        }
    }

    private List<SavedCoroutine.State> readStates(List<SavedCoroutine.Variable> variables, int parameterCount) {
        var count = input.readCount(STATE_BYTES, "states");
        var states = new ArrayList<SavedCoroutine.State>(count);
        // The state whose live set holds each variable, as the live sets are read: a mark, never cleared.
        var marks = new int[variables.size()];
        for (var state = 1; state <= count; state++) {
            var formOffset = input.position();
            var form = input.readByte();
            if (form > lastForm) {
                throw input.failure(formOffset, "unknown state form " + form);
            }
            var callee = -1;
            if (form == SaveFormat.FORM_CALL) {
                var calleeOffset = input.position();
                var reference = input.readVarint();
                if (reference > Integer.MAX_VALUE) {
                    throw input.failure(calleeOffset, "function " + reference + " does not exist");
                }
                callee = (int) reference;
            }
            var liveOffset = input.position();
            var liveSet = readLiveSet(variables.size());
            if (liveSet.size() < parameterCount || !holdsParameters(liveSet, parameterCount)) {
                throw input.failure(liveOffset, "the live set of state " + state + " lacks a parameter");
            }
            for (var position : liveSet) {
                marks[position] = state;
            }
            for (var position : liveSet) {
                var variable = variables.get(position);
                if (variable.role() != SaveFormat.ROLE_PLAIN && marks[variable.held()] != state) {
                    throw input.failure(
                            liveOffset,
                            "the live set of state " + state + " holds the loop counter " + position
                                    + " without its held collection");
                }
            }
            states.add(new SavedCoroutine.State(form, callee, liveSet));
        }
        return states;
    }

    private List<Integer> readLiveSet(int variableCount) {
        var count = input.readCount(1, "live frame variables");
        var liveSet = new ArrayList<Integer>(count);
        var previous = -1;
        for (var index = 0; index < count; index++) {
            var positionOffset = input.position();
            var position = input.readIndex(variableCount, "frame variable");
            if (position <= previous) {
                throw input.failure(positionOffset, "the live set is not in increasing order");
            }
            previous = position;
            liveSet.add(position);
        }
        return liveSet;
    }

    /// Returns whether `liveSet`, increasing, starts with the parameters, the first `parameterCount` positions.
    private static boolean holdsParameters(List<Integer> liveSet, int parameterCount) {
        for (var position = 0; position < parameterCount; position++) {
            if (liveSet.get(position) != position) {
                return false;
            }
        }
        return true;
    }
}
