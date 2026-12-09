package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.Nullable;

/// Members with JSpecify nullness in the package's null-marked scope (milestone 3 design 5.1): `@Nullable` results,
/// parameters and fields, non-null ones, a result of a type variable, which is nullable, and a method and a field
/// declared non-null that are nonetheless `null`, which trap when a script reads them.
///
/// @param <T> the type of the entity it holds
public final class Nullness<T extends Entity> {

    /// A nullable field, `null` until a script or Java code sets it.
    @ScriptField
    public @Nullable Hero companion;

    /// A non-null field, which [#broken()] leaves `null` nonetheless.
    @ScriptField
    public Hero leader;

    private final T held;

    private Nullness(T held) {
        this.held = held;
        this.leader = new Hero("Leader");
    }

    /// Returns an object holding a hero named `name`.
    public static Nullness<Hero> holding(String name) {
        return new Nullness<>(new Hero(name));
    }

    /// Returns an object whose non-null field [#leader] is `null`.
    @SuppressWarnings("NullAway")
    public static Nullness<Hero> broken() {
        var broken = holding("Broken");
        broken.leader = null;
        return broken;
    }

    /// Returns the entity held: a result of a type variable, which may be `null` when the type argument is nullable.
    public T held() {
        return held;
    }

    /// Returns a hero named `Maybe` if `present`, else `null`.
    public @Nullable Hero maybeHero(boolean present) {
        return present ? new Hero("Maybe") : null;
    }

    /// Returns the name `Maybe` if `present`, else `null`.
    public @Nullable String maybeName(boolean present) {
        return present ? "Maybe" : null;
    }

    /// Returns the name of `hero`, or `nobody` if it is `null`.
    public String describe(@Nullable Hero hero) {
        return hero == null ? "nobody" : hero.name();
    }

    /// Returns the name of `hero`, which must not be `null`.
    public String name(Hero hero) {
        return hero.name();
    }

    /// Returns `null`, though its result is declared non-null.
    @SuppressWarnings("NullAway")
    public Hero brokenHero() {
        return null;
    }
}
