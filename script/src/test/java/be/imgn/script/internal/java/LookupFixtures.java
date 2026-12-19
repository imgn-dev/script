package be.imgn.script.internal.java;

import java.lang.invoke.MethodHandles;

/// Types of a package the module does not export, which scripts reach only through a lookup of this package
/// (design 5.15): a package-private record and a public one.
public final class LookupFixtures {

    /// The lookup of this package, which can access its types.
    public static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    /// The package-private record [Loot].
    public static final Class<? extends Record> LOOT = Loot.class;

    private LookupFixtures() {}

    /// Returns a new [Loot] of `gold`.
    public static Object loot(int gold) {
        return new Loot(gold);
    }

    /// A record of a package the module does not export, public.
    ///
    /// @param value its value
    public record Coin(int value) {}

    /// A package-private record.
    record Loot(int gold) {}
}
