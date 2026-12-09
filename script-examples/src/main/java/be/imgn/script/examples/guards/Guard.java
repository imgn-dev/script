package be.imgn.script.examples.guards;

/// A guard of the wall. The host creates the guards with their written orders; the guards script reads the orders,
/// and steers each guard every tick by choosing where it heads for and how alert it is.
///
/// Every public member is visible to scripts except [#teleport(int)], which the host hides.
public final class Guard {

    /// How far a guard sees the thief, in positions along the wall. Scripts read it as `Guard.SIGHT_RANGE`.
    public static final int SIGHT_RANGE = 3;

    /// How far a guard hears a noise, in positions along the wall. Scripts read it as `Guard.HEARING_RANGE`.
    public static final int HEARING_RANGE = 6;

    private final String name;
    private final String orders;
    private int position;
    private int goal;
    private Route route;
    private Alert alert = Alert.CALM;

    /// Creates a calm guard holding its post at `position` until it follows a route.
    ///
    /// @param name the guard's name
    /// @param position where the guard stands
    /// @param orders the guard's written orders, for [Route#parse(String)]
    public Guard(String name, int position, String orders) {
        this.name = name;
        this.orders = orders;
        this.position = position;
        this.goal = position;
        this.route = new Route(position, position);
    }

    /// {@return the guard's name}
    public String name() {
        return name;
    }

    /// {@return the guard's written orders}
    public String orders() {
        return orders;
    }

    /// {@return where the guard stands on the wall}
    public int position() {
        return position;
    }

    /// {@return where the guard is heading for}
    public int goal() {
        return goal;
    }

    /// {@return the guard's patrol}
    public Route route() {
        return route;
    }

    /// {@return how alert the guard is}
    public Alert alert() {
        return alert;
    }

    /// Gives the guard a new patrol, which it starts by heading for the route's home end.
    ///
    /// @param newRoute the patrol
    public void follow(Route newRoute) {
        route = newRoute;
        goal = newRoute.home();
    }

    /// Makes the guard head for `target`.
    ///
    /// @param target where the guard goes next
    public void headFor(int target) {
        goal = target;
    }

    /// Moves the guard one position towards its goal, or not at all if it is there.
    public void step() {
        position += Integer.signum(goal - position);
    }

    /// Sets how alert the guard is.
    ///
    /// @param newAlert the guard's alert level
    public void raise(Alert newAlert) {
        alert = newAlert;
    }

    /// Puts the guard at `newPosition` at once, as a level editor would. Guards in the game walk: the host hides this
    /// method from scripts, so a script that calls it does not compile.
    ///
    /// @param newPosition where the guard stands next
    public void teleport(int newPosition) {
        position = newPosition;
        goal = newPosition;
    }
}
