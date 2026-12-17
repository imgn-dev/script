package be.imgn.script.docs.examples.javaclasses;

import java.util.Map;

/// The spells the party knows, which scripts look up by name.
public final class Spellbook {

    private static final Map<String, Element> SPELLS =
            Map.of("fireball", Element.FIRE, "frost", Element.ICE, "thunder", Element.STORM);

    private Spellbook() {}

    /// Returns the element of the spell `spell`.
    public static Element element(String spell) throws UnknownSpellException {
        var element = SPELLS.get(spell);
        if (element == null) {
            throw new UnknownSpellException(spell);
        }
        return element;
    }

    /// Returns how many spells the book holds.
    public static long size() {
        return SPELLS.size();
    }

    /// Returns the share of a caster's mana that any spell costs.
    public static double castCost() {
        return 0.25;
    }
}
