package be.imgn.script.examples.events;

import java.util.ArrayList;
import java.util.List;

/// The host's clock, which counts the turns of the fight and rings the alarms scripts set on it. Scripts see
/// [#after(int, Alarm)] only; the host advances the clock.
public final class Timer {

    private final List<Pending> pending = new ArrayList<>();
    private int now;

    /// Sets an alarm that rings once, `turns` turns from now.
    ///
    /// A script passes a script function, which the engine converts to an [Alarm]: the host keeps a frozen copy of
    /// it, holding the values the function had captured when it was passed.
    ///
    /// @param turns how many turns from now the alarm rings, at least 1
    /// @param alarm what runs when it rings
    public void after(int turns, Alarm alarm) {
        pending.add(new Pending(now + Math.max(turns, 1), alarm));
    }

    /// Advances the clock by one turn and rings the alarms that are due, in the order they were set. An alarm may
    /// set another, which rings at a later turn.
    void tick() {
        now++;
        var due = new ArrayList<Alarm>();
        pending.removeIf(entry -> {
            if (entry.turn() > now) {
                return false;
            }
            due.add(entry.alarm());
            return true;
        });
        due.forEach(Alarm::ring);
    }

    /// An alarm and the turn it rings at.
    private record Pending(int turn, Alarm alarm) {}
}
