package be.imgn.script.examples.guards;

/// How alert a [Guard] is. Scripts read the constants as static fields (`Alert.ALARMED`) and compare them with `==`.
public enum Alert {
    /// Walking the patrol.
    CALM,
    /// Searching where a noise came from, or where the thief was last seen.
    SUSPICIOUS,
    /// Chasing the thief in sight.
    ALARMED
}
