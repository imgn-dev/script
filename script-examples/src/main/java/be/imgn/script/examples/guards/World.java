package be.imgn.script.examples.guards;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The wall of a keep at night: its guards, the thief sneaking along it, and the noises of the current tick.
/// Positions are numbered along the wall.
///
/// The host declares this class with a narrowed set of members: scripts may look at the world and catch the thief,
/// but only the host adds guards, moves the thief, makes noises and ends a tick. [GuardsExample] lists the members
/// scripts see.
public final class World {

    private final List<Guard> guards = new ArrayList<>();
    private final List<Noise> noises = new ArrayList<>();
    private int thiefPosition;
    private @Nullable Guard captor;

    /// Creates a wall with the thief at `thiefPosition` and no guards.
    ///
    /// @param thiefPosition where the thief climbs onto the wall
    public World(int thiefPosition) {
        this.thiefPosition = thiefPosition;
    }

    /// The distance between two positions of the wall.
    ///
    /// @param from a position
    /// @param to another position
    /// @return how many steps lead from one to the other
    public static int distance(int from, int to) {
        return Math.abs(to - from);
    }

    /// {@return how many guards watch the wall}
    public int guardCount() {
        return guards.size();
    }

    /// The guard at `index`, in the order the host added them.
    ///
    /// @param index the guard's index, from 0 to [#guardCount()] excluded
    /// @return the guard
    public Guard guard(int index) {
        return guards.get(index);
    }

    /// {@return where the thief is}
    public int thiefPosition() {
        return thiefPosition;
    }

    /// The nearest noise of this tick that a guard at `position` can hear, or `null` if there is none. Scripts see
    /// the result as a `Noise?`, which they check with `if let` before using it.
    ///
    /// @param position where the guard stands
    /// @param range how far the guard hears
    /// @return the nearest noise within `range`, or `null`
    public @Nullable Noise noiseNear(int position, int range) {
        @Nullable Noise nearest = null;
        for (var noise : noises) {
            var noiseDistance = distance(position, noise.position());
            if (noiseDistance <= range && (nearest == null || noiseDistance < distance(position, nearest.position()))) {
                nearest = noise;
            }
        }
        return nearest;
    }

    /// Records that `guard` caught the thief. The first guard to do so keeps the credit.
    ///
    /// @param guard the guard who reached the thief
    public void catchThief(Guard guard) {
        if (captor == null) {
            captor = guard;
        }
    }

    /// Adds a guard to the wall. Host only.
    ///
    /// @param guard the guard
    public void addGuard(Guard guard) {
        guards.add(guard);
    }

    /// Moves the thief. Host only.
    ///
    /// @param position where the thief goes
    public void moveThief(int position) {
        thiefPosition = position;
    }

    /// Makes a noise that guards can hear until the end of the tick. Host only.
    ///
    /// @param noise the noise
    public void makeNoise(Noise noise) {
        noises.add(noise);
    }

    /// Ends the tick: its noises fade. Host only.
    public void endTick() {
        noises.clear();
    }

    /// {@return the guard who caught the thief, or `null` while the thief is free} Host only.
    public @Nullable Guard captor() {
        return captor;
    }
}
