package be.imgn.script.examples.guards;

import java.io.Serial;

/// Thrown by [Route#parse(String)] for orders that are not a route. The host maps it for scripts, so a script gets the
/// message as an `Err` instead of a trap.
public final class RouteFormatException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    /// Creates the exception.
    ///
    /// @param message what is wrong with the orders
    public RouteFormatException(String message) {
        super(message);
    }
}
