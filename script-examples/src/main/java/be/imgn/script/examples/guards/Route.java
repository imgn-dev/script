package be.imgn.script.examples.guards;

import java.util.regex.Pattern;

/// The patrol of a [Guard]: the guard walks from `home` to `away` and back, again and again. A route whose ends are
/// the same position is a post the guard holds.
///
/// @param home the end where the patrol starts
/// @param away the other end
public record Route(int home, int away) {

    /// Two positions of at most two digits, such as `2-8`.
    private static final Pattern NOTATION = Pattern.compile("([0-9]{1,2})-([0-9]{1,2})");

    /// Reads a route from written orders such as `2-8`, a patrol from 2 to 8 and back. It has no side effects, so a
    /// script may call it once for each outcome it handles.
    ///
    /// @param orders the orders, in the form `home-away`
    /// @return the route
    /// @throws RouteFormatException if `orders` is not a route
    public static Route parse(String orders) throws RouteFormatException {
        var matcher = NOTATION.matcher(orders);
        if (!matcher.matches()) {
            throw new RouteFormatException("'" + orders + "' is not a route such as 2-8");
        }
        return new Route(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
    }
}
