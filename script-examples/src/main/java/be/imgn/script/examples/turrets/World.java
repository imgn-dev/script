package be.imgn.script.examples.turrets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/// The battlefield: the drones of the wave, the mounts on which the turrets stand, and the headings of the turrets
/// as the host's display shows them. The base is at the origin; north is along the z axis.
///
/// Scripts see the public members. Building the battlefield and moving the drones are the host's, so those members
/// are not public.
public final class World {

    private final List<Drone> drones;
    private final Map<String, Vector3> mounts;
    private final SequencedMap<String, Orientation> headings = new LinkedHashMap<>();

    World(List<Drone> drones, Map<String, Vector3> mounts) {
        this.drones = List.copyOf(drones);
        this.mounts = Map.copyOf(mounts);
    }

    /// {@return how many drones the wave has, shot down or not}
    public int droneCount() {
        return drones.size();
    }

    /// The drone at `index`, in the order of the wave.
    ///
    /// @param index the drone's index, from 0 to [#droneCount()] excluded
    /// @return the drone
    public Drone drone(int index) {
        return drones.get(index);
    }

    /// Where the turret named `turret` stands, which scripts receive as a `vec3`.
    ///
    /// @param turret the turret's name
    /// @return the turret's mount
    /// @throws IllegalArgumentException if no mount has that name
    public Vector3 mount(String turret) {
        var mount = mounts.get(turret);
        if (mount == null) {
            throw new IllegalArgumentException("no turret mount is named " + turret);
        }
        return mount;
    }

    /// Shows the turret named `turret` facing `facing` on the host's display. A script passes its `quat` value,
    /// which arrives as an [Orientation].
    ///
    /// @param turret the turret's name
    /// @param facing which way the turret faces
    public void turn(String turret, Orientation facing) {
        headings.put(turret, facing);
    }

    /// {@return the drones of the wave} Host only.
    List<Drone> drones() {
        return drones;
    }

    /// {@return where each turret faces, by name, in the order the script first turned them} Host only.
    SequencedMap<String, Orientation> headings() {
        return headings;
    }

    /// Moves every drone that is still flying one tick further; a drone that reaches the base, level with it or past
    /// it to the south, crashes into it. Host only.
    ///
    /// @return the drones that crashed into the base during the move
    List<Drone> moveDrones() {
        var crashed = new ArrayList<Drone>();
        for (var drone : drones) {
            if (!drone.isDown()) {
                drone.move();
                if (drone.position().z() <= 0) {
                    drone.crash();
                    crashed.add(drone);
                }
            }
        }
        return crashed;
    }
}
